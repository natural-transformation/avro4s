package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.EncoderFactory
import org.openjdk.jmh.annotations.*

import java.io.ByteArrayOutputStream
import scala.jdk.CollectionConverters.*

object ProjectionDecodeBenchmarks {
  case class Row(id: Long, label: String, active: Boolean)
}

/** End-to-end streams, including preparation. Zero dropped fields is the equal-schema control. */
@State(Scope.Thread)
class ProjectionDecodeBenchmarks extends CodecBenchmarkParams {
  import ProjectionDecodeBenchmarks.*

  @Param(Array("0", "4", "32")) var dropped: Int = 0
  @Param(Array("1", "128")) var records: Int = 0

  private var writerSchema: Schema = _
  private var readerSchema: Schema = _
  private var decoder: Decoder[Row] = _
  private var binaryBytes: Array[Byte] = _
  private var fileBytes: Array[Byte] = _

  @Setup(Level.Trial)
  def prepare(): Unit = {
    readerSchema = AvroSchema[Row]
    decoder = Decoder[Row]
    writerSchema = Schema.createRecord(readerSchema.getName, null, readerSchema.getNamespace, false)
    val fields = readerSchema.getFields.asScala.map(f => new Schema.Field(f.name, f.schema))
    val omitted = (0 until dropped).map(i => new Schema.Field(s"omitted$i", Schema.create(Schema.Type.STRING)))
    writerSchema.setFields((omitted.take(dropped / 2) ++ fields ++ omitted.drop(dropped / 2)).asJava)
    val values = (0 until records).map { i =>
      val record = new GenericData.Record(writerSchema)
      record.put("id", 1000L + i)
      record.put("label", "a retained label")
      record.put("active", true)
      omitted.foreach(f => record.put(f.name, "a discarded field"))
      record
    }
    val binaryOut = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(binaryOut, null)
    val writer = new GenericDatumWriter[GenericData.Record](writerSchema)
    values.foreach(writer.write(_, binary))
    binary.flush()
    binaryBytes = binaryOut.toByteArray
    val fileOut = new ByteArrayOutputStream()
    val file = new DataFileWriter[GenericData.Record](writer).create(writerSchema, fileOut)
    values.foreach(file.append)
    file.close()
    fileBytes = fileOut.toByteArray
    val expected = records * 1000L + records.toLong * (records - 1) / 2
    require(binaryStream() == expected)
    require(dataFile() == expected)
  }

  private def sum(stream: AvroInputStream[Row]): Long =
    try {
      var total = 0L
      val values = stream.iterator
      while (values.hasNext) total += values.next().id
      total
    } finally stream.close()

  @Benchmark def binaryStream(): Long =
    sum(AvroInputStream.binary[Row](using decoder).from(binaryBytes).build(writerSchema, readerSchema))

  @Benchmark def dataFile(): Long =
    sum(AvroInputStream.data[Row](using decoder).from(fileBytes).buildWithReaderSchema(readerSchema))
}
