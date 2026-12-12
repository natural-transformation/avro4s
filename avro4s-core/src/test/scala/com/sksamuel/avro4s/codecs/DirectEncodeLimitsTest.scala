package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{Avro4sEncodingException, AvroOutputStream, Encoder, ScratchEncoder}
import org.apache.avro.{Schema, SchemaBuilder, SystemLimitException}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite

import java.io.OutputStream
import java.lang.management.ManagementFactory
import java.util.UUID

/** The limits of a stream: the size of one record, Avro's maximum string length, and what may be allocated. */
class DirectEncodeLimitsTest extends AnyFunSuite with StreamParity {

  private val string = SchemaBuilder.builder.stringType
  private val limitProperty = "org.apache.avro.limits.string.maxLength"

  /** Runs `body` with Avro's maximum string length set to `limit` bytes, then restores it. */
  private def withStringLimit[A](limit: Int)(body: => A): A = {
    // Avro reads the property once. This method of its own tests reads it again.
    val reset = classOf[SystemLimitException].getDeclaredMethod("resetLimits")
    reset.setAccessible(true)
    val before = Option(System.getProperty(limitProperty))
    System.setProperty(limitProperty, limit.toString)
    reset.invoke(null)
    try body
    finally {
      before.fold(System.clearProperty(limitProperty))(System.setProperty(limitProperty, _))
      reset.invoke(null)
    }
  }

  private val threads = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]

  /** The bytes this thread allocates per call of `body`. */
  private def allocatedPerCall(body: => Unit): Long = {
    val calls = 1000
    // Let the JVM resolve and compile this call site before measuring it.
    var warmup = 0
    while (warmup < calls) {
      body
      warmup += 1
    }
    val before = threads.getCurrentThreadAllocatedBytes
    var i = 0
    while (i < calls) {
      body
      i += 1
    }
    (threads.getCurrentThreadAllocatedBytes - before) / calls
  }

  test("the scratch array doubles, up to the largest array of the JVM") {
    val gib = 1 << 30
    ScratchEncoder.grownCapacity(128, 129L) shouldBe 256
    ScratchEncoder.grownCapacity(128, 1000L) shouldBe 1000
    // Doubling 1 GiB overflows an Int. The array must still grow by more than it needs.
    ScratchEncoder.grownCapacity(gib, gib + 1L) shouldBe Int.MaxValue - 8
    ScratchEncoder.grownCapacity(gib + gib / 2, gib + gib / 2 + 1L) shouldBe Int.MaxValue - 8
    ScratchEncoder.grownCapacity(gib, Int.MaxValue - 8L) shouldBe Int.MaxValue - 8
  }

  test("a record that does not fit into one array fails with a clear error") {
    val error = intercept[Avro4sEncodingException](ScratchEncoder.grownCapacity(1 << 30, Int.MaxValue - 7L))
    error.getMessage shouldBe "Cannot write a record of 2147483640 bytes: the limit is 2147483639 bytes per record"
    intercept[Avro4sEncodingException](ScratchEncoder.grownCapacity(128, 1L << 32))
  }

  test("strings around a lowered limit write the same bytes, or fail the same way, as on the generic path") {
    val limit = 20
    val texts = for (n <- 0 to 30; char <- Seq("a", "é", "日", "😀", "\ud800")) yield char * n
    val mixed = (0 to 30).map(n => "a" * n + "é")
    withStringLimit(limit) {
      streamsLikeGenericPath(Encoder[String], string)((texts ++ mixed)*)
      streamsLikeGenericPath(Encoder[Option[String]], SchemaBuilder.unionOf.nullType.and.stringType.endUnion)(texts.map(Some(_))*)
      streamsLikeGenericPath(Encoder[List[String]], SchemaBuilder.array.items.stringType)(texts.map(List("x", _))*)
      // The generic path makes no Utf8 of a map key, so a key has no limit.
      streamsLikeGenericPath(Encoder[Map[String, String]], SchemaBuilder.map.values.stringType)(texts.map(text => Map(text -> "v", "k" -> text))*)
      byStream(Encoder[String], string)("a" * limit, "a" * (limit + 1)).outcomes shouldBe Seq("ok", classOf[SystemLimitException].getName)
    }
  }

  test("strings around a lowered limit, written to an encoder that is not a stream's") {
    import DirectEncodeFixtures.{directBufferedBytes, genericBytes}
    def outcome(bytes: => Array[Byte]) = scala.util.Try(bytes.toSeq).toEither.left.map(_.toString)
    val texts = for (n <- 0 to 30; char <- Seq("a", "é", "日", "\ud800")) yield char * n
    withStringLimit(20) {
      texts.foreach { text =>
        withClue(s"$text: ") {
          outcome(directBufferedBytes(Encoder[String], string, text)) shouldBe outcome(genericBytes(Encoder[String], string, text))
        }
      }
    }
  }

  test("UUIDs respect the string limit on streams and standalone direct writers") {
    import DirectEncodeFixtures.{directBufferedBytes, genericBytes}
    def outcome(bytes: => Array[Byte]) = scala.util.Try(bytes.toSeq).toEither.left.map(_.toString)
    val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
    val encoder = Encoder[UUID]
    val optionalSchema = SchemaBuilder.unionOf.nullType.and.stringType.endUnion
    for (limit <- Seq(20, 35, 36, 37)) withStringLimit(limit) {
      withClue(s"string limit $limit: ") {
        streamsLikeGenericPath(encoder, string)(uuid)
        streamsLikeGenericPath(Encoder[Option[UUID]], optionalSchema)(None, Some(uuid), None)
        streamsLikeGenericPath(Encoder[List[UUID]], SchemaBuilder.array.items.stringType)(Nil, List(uuid), Nil)
        val expected = if (limit < 36) classOf[SystemLimitException].getName else "ok"
        byStream(encoder, string)(uuid).outcomes shouldBe Seq(expected)
        outcome(directBufferedBytes(encoder, string, uuid)) shouldBe outcome(genericBytes(encoder, string, uuid))
      }
    }
  }

  test("UUIDs fill just the reserved bytes after a buffer grows") {
    val random = new java.util.Random(42)
    val writer = Encoder[UUID].directWriter(string)
    val out = new ScratchEncoder(1)
    for (length <- List(0, 1, 21, 127, 512, 2048)) {
      out.reset()
      val prefix = Array.fill[Byte](length)(13)
      val uuid = new UUID(random.nextLong(), random.nextLong())
      out.writeFixed(prefix)
      writer.write(uuid, out)
      out.writeBoolean(true)
      out.toByteArray shouldBe (prefix ++ Array[Byte](72) ++ uuid.toString.getBytes("US-ASCII") ++ Array[Byte](1))
    }
  }

  test("writing a UUID into a reused scratch buffer allocates nothing") {
    assume(threads.isThreadAllocatedMemorySupported && threads.isThreadAllocatedMemoryEnabled)
    val writer = Encoder[UUID].directWriter(string)
    val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
    val scratch = new ScratchEncoder(37)
    allocatedPerCall {
      scratch.reset()
      writer.write(uuid, scratch)
    } shouldBe 0L
    scratch.size shouldBe 37
  }

  test("longer strings around a lowered limit") {
    val texts = for (n <- 90 to 110; char <- Seq("a", "é", "日")) yield char * n
    withStringLimit(200) {
      streamsLikeGenericPath(Encoder[String], string)(texts*)
    }
  }

  test("a string that a lowered limit allows does not cost an exception") {
    assume(threads.isThreadAllocatedMemorySupported)
    val writer = Encoder[String].directWriter(string)
    val scratch = new ScratchEncoder(1024)
    val texts = Seq("a" * 50, "a" * 90, "é" * 45)
    // One byte array at most. An exception with its stack trace takes far more than this.
    withStringLimit(100) {
      texts.foreach(text => allocatedPerCall { scratch.reset(); writer.write(text, scratch) } should be < 400L)
    }
  }

  test("writing up to 24 ASCII chars allocates nothing") {
    assume(threads.isThreadAllocatedMemorySupported)
    val writer = Encoder[String].directWriter(string)
    val scratch = new ScratchEncoder(1024)
    for (length <- Seq(0, 1, 16, 24)) {
      val text = "a" * length
      withClue(s"$length chars: ") { allocatedPerCall { scratch.reset(); writer.write(text, scratch) } shouldBe 0L }
    }
  }

  test("a stream with a custom encoder at the root makes no copy of the record") {
    assume(threads.isThreadAllocatedMemorySupported)
    val text = new Utf8("x" * 100000)
    val custom: Encoder[Utf8] = new Encoder[Utf8] {
      def encode(schema: Schema): Utf8 => AnyRef = value => value
    }
    allocatedPerCall {
      val stream = AvroOutputStream.binary[Utf8](string, custom).to(OutputStream.nullOutputStream()).build()
      stream.write(text)
      stream.close()
    } should be < 20000L
  }

  test("map keys and Java strings of up to 63 ASCII chars allocate nothing") {
    assume(threads.isThreadAllocatedMemorySupported)
    val javaString = Encoder[String].directWriter(DirectEncodeNullValueTest.javaStringSchema)
    val intMap = Encoder[Map[String, Int]].directWriter(SchemaBuilder.map.values.intType)
    val scratch = new ScratchEncoder(1024)
    for (length <- Seq(1, 24, 25, 36, 63)) withClue(s"$length chars: ") {
      val text = "a" * length
      // More than 4 entries: the key iterator of a smaller Map costs one object.
      val map = (1 to 8).map(i => ("a" * (length - 1) + i) -> i).toMap
      allocatedPerCall { scratch.reset(); javaString.write(text, scratch) } shouldBe 0L
      allocatedPerCall { scratch.reset(); intMap.write(map, scratch) } shouldBe 0L
    }
  }

  test("strings of every length from 0 to 130 chars, all ASCII and with one other char at every place") {
    def texts(length: Int): Seq[String] = {
      val ascii = "x" * length
      ascii +: (for (i <- 0 until length; char <- Seq('\u007f', '\u0080', 'é', '日', '\ud800')) yield ascii.updated(i, char))
    }
    (0 to 130).foreach(length => streamsLikeGenericPath(Encoder[String], string)(texts(length)*))
  }
}
