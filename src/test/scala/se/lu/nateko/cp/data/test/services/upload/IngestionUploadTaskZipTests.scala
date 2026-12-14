package se.lu.nateko.cp.data.test.services.upload

import akka.actor.ActorSystem
import akka.stream.scaladsl.Source
import akka.util.ByteString
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import se.lu.nateko.cp.data.api.CpDataParsingException
import se.lu.nateko.cp.data.api.CpMetaVocab
import se.lu.nateko.cp.data.formats.ColumnsMeta
import se.lu.nateko.cp.data.formats.PlainColumn
import se.lu.nateko.cp.data.formats.ValueFormat.*
import se.lu.nateko.cp.data.services.upload.*
import se.lu.nateko.cp.data.streams.ZipValidator.Result.*
import se.lu.nateko.cp.meta.core.data.*

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

class IngestionUploadTaskZipTests extends AnyFunSuite with BeforeAndAfterAll:

	private given system: ActorSystem = ActorSystem("IngestionUploadTaskZipTests")
	import system.dispatcher

	private val tmpDir: Path = Files.createTempDirectory("IngestionUploadTaskZipTests")

	override def afterAll(): Unit =
		system.terminate()
		Files.walk(tmpDir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete)

	private def res(uri: URI) = UriResource(uri, None, Nil)
	private val dummy = res(URI("http://example.org/dummy"))

	private val zipCsvSpec = DataObjectSpec(
		self = res(URI("http://example.org/zipCsvSpec")),
		project = Project(dummy, None),
		theme = DataTheme(dummy, URI("http://example.org/icon"), None),
		format = ObjectFormat(res(CpMetaVocab.ObjectFormats.csvWithIso8601tsFirstCol), None),
		encoding = res(CpMetaVocab.zipEncoding),
		dataLevel = 2,
		specificDatasetType = DatasetType.StationTimeSeries,
		datasetSpec = None,
		documentation = Nil,
		keywords = None
	)

	private val colsMeta = ColumnsMeta(Seq(
		PlainColumn(Iso8601DateTime, "TIMESTAMP", isOptional = false, dummy.uri, None),
		PlainColumn(FloatValue, "value", isOptional = false, dummy.uri, None)
	))

	private val plainCsv = ByteString("TIMESTAMP,value\n2020-01-01T00:00:00Z,1.5\n")

	private def ingest(bytes: ByteString, isReingestion: Boolean): UploadTaskResult =
		val origFile = Files.createTempFile(tmpDir, "orig", null)
		val ingSpec =
			if isReingestion then new IngestionSpec(zipCsvSpec, Some(1), None, None) with Reingestion
			else new IngestionSpec(zipCsvSpec, Some(1), None, None)
		val task = new IngestionUploadTask(ingSpec, origFile, colsMeta)
		Await.result(Source.single(bytes).runWith(task.sink), 5.seconds)

	test("New upload of non-ZIP bytes fails with the parsing message, not a generic stream error"){
		ingest(plainCsv, isReingestion = false) match
			case IngestionFailure(err: CpDataParsingException) =>
				assert(err.getMessage === "Not a ZIP file")
			case other =>
				fail(s"Expected IngestionFailure(CpDataParsingException), got $other")
	}

	test("Upload report for rejected non-ZIP bytes carries the message"){
		val report = UploadResult(Seq(ingest(plainCsv, isReingestion = false))).makeReport
		assert(report === Left("IngestionFailure: Not a ZIP file"))
	}

	test("New upload of an empty file fails with the empty-file message"){
		ingest(ByteString.empty, isReingestion = false) match
			case IngestionFailure(err: CpDataParsingException) =>
				assert(Some(err.getMessage) === NoData.errorMessage)
			case other =>
				fail(s"Expected IngestionFailure(CpDataParsingException), got $other")
	}

	test("Re-ingestion of non-ZIP bytes still falls back to reading them as plain data"){
		ingest(plainCsv, isReingestion = true) match
			case IngestionSuccess(_) => succeed
			case other => fail(s"Expected IngestionSuccess, got $other")
	}

end IngestionUploadTaskZipTests
