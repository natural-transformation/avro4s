package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{DefaultAwareDatumReader, ReleasingData, ReleasingDatumReader}
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericRecord}
import org.apache.avro.io.{DecoderFactory, ResolvingDecoder}
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.{Millis, Seconds, Span}
import java.lang.ref.WeakReference
import scala.jdk.CollectionConverters.*

/** Avro 1.12.2 keys the classic resolver cache by writer, then reader, on the reading thread. */
private[codecs] object ClassicResolverCache {
  private val local = {
    val field = classOf[GenericDatumReader[?]].getDeclaredField("RESOLVER_CACHE")
    field.setAccessible(true)
    field.get(null).asInstanceOf[ThreadLocal[java.util.Map[Schema, java.util.Map[Schema, ResolvingDecoder]]]]
  }

  def cache = local.get()

  // A file reparses its writer schema and the JSON reader wraps each schema in an array.
  def containsReader(reader: Schema): Boolean = cache.values().asScala.exists { readers =>
    readers.containsKey(reader) || readers.keySet().asScala.exists { schema =>
      schema != null && schema.getType == Schema.Type.ARRAY && (schema.getElementType eq reader)
    }
  }
}

class ClassicSchemaRetentionTest extends AnyFunSuite with Matchers with Eventually {
  import ClassicResolverCache.*
  override implicit val patienceConfig: PatienceConfig = PatienceConfig(Span(10, Seconds), Span(50, Millis))
  private def schema(): Schema = new Schema.Parser().parse(
    """{"type":"record","name":"Node","fields":[{"name":"value","type":"int"},{"name":"next","type":["null","Node"],"default":null}]}""")
  private val bytes = Array[Byte](2, 0)
  private def input = DecoderFactory.get().binaryDecoder(bytes, null)

  test("vanilla classic Avro retains recursive schemas through the cached field order") {
    val s = schema()
    new GenericDatumReader[Any](s, s, new GenericData().setFastReaderEnabled(false)).read(null, input)
    try {
      containsReader(s) shouldBe true
      val resolver = cache.get(s).get(s)
      resolver.configure(input)
      resolver.readFieldOrder()(1).schema().getTypes.get(1) should be theSameInstanceAs s
    } finally cache.remove(s)
  }

  test("the cache check detects the JSON reader's array wrapper with a distinct writer") {
    val reader = schema()
    val writerArray = Schema.createArray(schema())
    val readerArray = Schema.createArray(reader)
    val classic = new GenericDatumReader[Any](writerArray, readerArray, new GenericData().setFastReaderEnabled(false))
    try {
      classic.read(null, DecoderFactory.get().binaryDecoder(Array[Byte](0), null))
      containsReader(reader) shouldBe true
      containsReader(schema()) shouldBe false
    } finally cache.remove(writerArray)
  }

  test("ReleasingData classic reads and DefaultAwareDatumReader release recursive schemas") {
    val enabled = GenericData.get.isFastReaderEnabled
    GenericData.get.setFastReaderEnabled(false)
    try {
      def read(defaultAware: Boolean): WeakReference[Schema] = {
        val s = schema()
        val reader = if (defaultAware) new DefaultAwareDatumReader[Any](s, s)
          else ReleasingData.createDatumReader(s, s).asInstanceOf[org.apache.avro.io.DatumReader[Any]]
        reader.read(null, input).asInstanceOf[GenericRecord].get("value").asInstanceOf[Int] shouldBe 1
        cache.containsKey(s) shouldBe false
        new WeakReference(s)
      }
      val references = List.fill(10)(List(read(false), read(true))).flatten
      eventually {
        System.gc()
        references.count(_.get() != null) shouldBe 0
      }
    } finally GenericData.get.setFastReaderEnabled(enabled)
  }

  test("owned resolvers preserve aliases, defaults, promotion, reuse, schema changes and subclass field hooks") {
    val writer = schema()
    def expected(default: String) = new Schema.Parser().parse(
      s"""{"type":"record","name":"Node","fields":[{"name":"renamed","aliases":["value"],"type":"long"},{"name":"extra","type":"string","default":"$default"},{"name":"next","type":["null","Node"],"default":null}]}""")
    val reader = new ReleasingDatumReader[GenericRecord](writer, expected("first"), new GenericData().setFastReaderEnabled(false))
    val record = reader.read(null, input)
    record.get("renamed").asInstanceOf[Long] shouldBe 1L
    record.get("extra").toString shouldBe "first"
    reader.read(record, input) should be theSameInstanceAs record
    reader.setExpected(expected("second"))
    reader.read(null, input).get("extra").toString shouldBe "second"
    val reordered = new Schema.Parser().parse(
      """{"type":"record","name":"Node","fields":[{"name":"next","type":["null","Node"],"default":null},{"name":"value","type":"int"}]}""")
    reader.setSchema(reordered)
    reader.read(null, DecoderFactory.get().binaryDecoder(Array[Byte](0, 4), null)).get("renamed").asInstanceOf[Long] shouldBe 2L

    var fields = 0
    val aware = new DefaultAwareDatumReader[Any](writer, writer) {
      override def readField(record: Any, field: Schema.Field, old: Any, in: ResolvingDecoder, state: Any): Unit = {
        fields += 1
        super.readField(record, field, old, in, state)
      }
    }
    aware.read(null, input)
    fields shouldBe 2
  }

  test("nonrecursive classic schemas continue to use Avro's existing resolver path") {
    val s = Schema.create(Schema.Type.INT)
    val reader = new ReleasingDatumReader[Any](s, s, new GenericData().setFastReaderEnabled(false))
    try {
      reader.read(null, DecoderFactory.get().binaryDecoder(Array[Byte](2), null)) shouldBe 1
      cache.containsKey(s) shouldBe true
    } finally cache.remove(s)
  }
}
