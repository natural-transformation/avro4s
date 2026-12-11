package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import org.apache.avro.{Conversion, LogicalType, Schema}
import org.apache.avro.generic.{GenericData, GenericRecord}
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.{Millis, Seconds, Span}

import java.io.ByteArrayOutputStream
import scala.ref.WeakReference

object SchemaReleaseTest {
  case class Message(id: Int, text: String)
  case class ReaderKind(name: String)
}

/** Streams do not keep the schemas in memory that they have read with. */
class SchemaReleaseTest extends AnyFunSuite with Matchers with Eventually {
  import SchemaReleaseTest.*

  override implicit val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = Span(10, Seconds), interval = Span(50, Millis))

  private val schema = AvroSchema[Message]
  private def newSchema(): Schema = new Schema.Parser().parse(schema.toString)

  // Decodes each value to the schema that it was read with.
  private val readSchema: Decoder[Schema] = new Decoder[Schema] {
    override def decode(schema: Schema): Any => Schema = _ => schema
  }

  private def written(builder: AvroOutputStreamBuilder[Message]): Array[Byte] = {
    val bytes = new ByteArrayOutputStream()
    val out = builder.to(bytes).build()
    out.write(Message(1, "hello"))
    out.close()
    bytes.toByteArray
  }

  /** Each call of `read` must read a value, and return the schema object that it was read with. */
  private def shouldFreeSchemas(read: () => Schema) = {
    val schemas = List.fill(20)(WeakReference(read()))
    eventually {
      System.gc()
      schemas.count(_.get.isDefined) shouldBe 0
    }
  }

  test("data files free the schemas in the files") {
    val file = written(AvroOutputStream.data[Message])
    shouldFreeSchemas(() => AvroInputStream.data[Schema](using readSchema).from(file).build.iterator.next())
  }

  test("binary streams free their schemas") {
    val bytes = written(AvroOutputStream.binary[Message])
    shouldFreeSchemas { () =>
      val schema = newSchema()
      AvroInputStream.binary[Schema](using readSchema).from(bytes).build(schema, schema).iterator.next()
    }
  }

  test("schema evolution releases the schemas of record-valued defaults") {
    val bytes = written(AvroOutputStream.binary[Message])
    val recordDecoder = new Decoder[GenericRecord] {
      def decode(schema: Schema): Any => GenericRecord = _.asInstanceOf[GenericRecord]
    }
    def evolved(name: String) =
      s"""{"type":"record","name":"${schema.getFullName}","fields":[
         |  {"name":"id","type":"int"},
         |  {"name":"extra","type":{"type":"record","name":"$name","fields":[
         |    {"name":"n","type":"int"}]},"default":{"n":42}}
         |]}""".stripMargin
    // Distinct types prevent Avro from serving one cached default to every read.
    val names = Iterator.from(1).map(i => s"Extra$i")
    shouldFreeSchemas { () =>
      val reader = new Schema.Parser().parse(evolved(names.next()))
      val in = AvroInputStream.binary[GenericRecord](using recordDecoder).from(bytes).build(schema, reader)
      try {
        val extra = in.iterator.next().get("extra").asInstanceOf[GenericRecord]
        extra.get("n") shouldBe Integer.valueOf(42)
        extra.getSchema
      } finally in.close()
    }
  }

  test("json streams free their schemas") {
    val json = written(AvroOutputStream.json[Message])
    shouldFreeSchemas { () =>
      val schema = newSchema()
      AvroInputStream.json[Schema](using readSchema).from(json).build(schema, schema).iterator.next()
    }
  }

  test("streams use the conversions and the kind of reader that were set on GenericData.get") {
    // Converts each string to the kind of reader that it was read with.
    val logicalType = new LogicalType("kind-of-reader")
    val conversion = new Conversion[ReaderKind] {
      override def getConvertedType: Class[ReaderKind] = classOf[ReaderKind]
      override def getLogicalTypeName: String = logicalType.getName
      override def fromCharSequence(value: CharSequence, schema: Schema, logicalType: LogicalType): ReaderKind =
        ReaderKind(if (Thread.currentThread.getStackTrace.exists(_.getClassName.contains("FastReader"))) "fast" else "classic")
    }
    val readerKind: Decoder[ReaderKind] = new Decoder[ReaderKind] {
      override def decode(schema: Schema): Any => ReaderKind = _.asInstanceOf[ReaderKind]
    }
    val schema = logicalType.addToSchema(Schema.create(Schema.Type.STRING))
    val bytes = Array[Byte](2, 'a')
    def kindOfReader = AvroInputStream.binary[ReaderKind](using readerKind).from(bytes).build(schema, schema).iterator.next()

    val wasFast = GenericData.get.isFastReaderEnabled
    try withConversion(conversion) {
      GenericData.get.setFastReaderEnabled(true)
      kindOfReader shouldBe ReaderKind("fast")
      GenericData.get.setFastReaderEnabled(false)
      kindOfReader shouldBe ReaderKind("classic")
    } finally GenericData.get.setFastReaderEnabled(wasFast)
    GenericData.get.getConversionFor(logicalType) shouldBe null
    GenericData.get.getConversionByClass(classOf[ReaderKind]) shouldBe null
  }

  /**
    * Adds the conversion to GenericData.get while `body` runs. Avro cannot take a conversion back, so it is
    * then removed from Avro's private maps. Other tests expect GenericData.get to have none of their own.
    */
  private def withConversion(conversion: Conversion[?])(body: => Unit): Unit = {
    def avroMap(field: String): java.util.Map[?, ?] = {
      val declared = classOf[GenericData].getDeclaredField(field)
      declared.setAccessible(true)
      declared.get(GenericData.get).asInstanceOf[java.util.Map[?, ?]]
    }
    GenericData.get.addLogicalTypeConversion(conversion)
    try body
    finally {
      avroMap("conversions").remove(conversion.getLogicalTypeName)
      avroMap("conversionsByClass").remove(conversion.getConvertedType)
    }
  }
}
