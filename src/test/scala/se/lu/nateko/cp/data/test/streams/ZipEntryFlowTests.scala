package se.lu.nateko.cp.data.test.streams

import akka.NotUsed
import akka.actor.ActorSystem
import akka.stream.Materializer
import akka.stream.scaladsl.FileIO
import akka.stream.scaladsl.Source
import akka.stream.scaladsl.StreamConverters
import akka.util.ByteString
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import se.lu.nateko.cp.data.api.CpDataParsingException
import se.lu.nateko.cp.data.streams.ZipValidator
import se.lu.nateko.cp.data.streams.ZipEntryFlow.*
import se.lu.nateko.cp.data.test.TestUtils

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

class ZipEntryFlowTests extends AnyFunSuite with BeforeAndAfterAll{
	private given system: ActorSystem = ActorSystem("ZipEntryFlowTests")
	val singleEntryUnzipIfZip = ZipValidator.unzipIfValid(singleEntryUnzip, isReingestion = true)
	val singleEntryUnzipStrict = ZipValidator.unzipIfValid(singleEntryUnzip, isReingestion = false)

	override def afterAll(): Unit = {
		system.terminate()
	}

	def testUnZip(fileName: String, content: String, bySingleBytes: Boolean = false) = {
		val nameSuff = if(bySingleBytes) " (byte by byte)" else ""
		test("Unzipping " + fileName + nameSuff){
			val basicSrc = FileIO.fromPath(TestUtils.getFileInTarget(fileName).toPath)

			val src = if(bySingleBytes)
					basicSrc.flatMapConcat(Source.apply).map(b => ByteString(b))
				else
					basicSrc

			val unzippedFut = src.via(singleEntryUnzipIfZip).runFold(ByteString.empty)(_ ++ _)
			val unzipped = Await.result(unzippedFut, 2.seconds).utf8String

			assert(unzipped === content)
		}
	}

	def testUnzipLarge(largeFileBaseName: String, byByte: Boolean = false) =
		testUnZip(largeFileBaseName + ".zip", getFileContent(largeFileBaseName), byByte)

	def getFileContent(fileName: String): String = {
		val innerFile = TestUtils.getFileInTarget(fileName)
		new String(Files.readAllBytes(innerFile.toPath), StandardCharsets.UTF_8)
	}

	testUnzipLarge("26NA20050107_CO2_underway_SOCATv3.tab")
	testUnzipLarge("realatc.CO2")
	testUnzipLarge("realatc.CO2", true)
	testUnZip("emptyFile.txt.zip", "")
	testUnZip("blablaText.txt.zip", "blablaText\n")
	testUnZip("blablaText.txt.zip", "blablaText\n", true)

	def testRoundTrip(title: String, content: String) =
		test(s"Round-trip test ($title)"){
			val zipEntrySrc: Source[FileEntry, NotUsed] = Source(List(
				ZipEntry("theOnlyFile.txt") -> Source.single(ByteString(content))
			))
			val res = getMultiEntryZipStream(zipEntrySrc, Some(0)).via(singleEntryUnzipIfZip).runFold(ByteString.empty)(_ ++ _)
			val gotBack = Await.result(res, 2.seconds).utf8String
			assert(gotBack.length === content.length)
			assert(gotBack === content)
		}

	testRoundTrip("short string", "bla bla bla bebebe mememe")
	testRoundTrip("empty string", "")
	testRoundTrip("5 kb file realatc.CO2", getFileContent("realatc.CO2"))
	testRoundTrip("72 kb file 26NA20050107_CO2_underway_SOCATv3.tab", getFileContent("26NA20050107_CO2_underway_SOCATv3.tab"))

	test("Unzipping with Java streams"){
		val fut = StreamConverters.fromInputStream(
			() => {
				val zipStream = getClass.getResourceAsStream("/26NA20050107_CO2_underway_SOCATv3.tab.zip")
				val zs = new ZipInputStream(zipStream)
				zs.getNextEntry()
				zs
			}
		).runFold(ByteString.empty)(_ ++ _)
		val content = Await.result(fut, 2.seconds).utf8String
		assert(content.length === 72044)
	}

	test("Unzipping empty stream"){
		val resFut = Source.empty[ByteString].via(singleEntryUnzipIfZip).runFold(ByteString.empty)(_ ++ _)
		val res = Await.result(resFut, 2.seconds)
		assert(res.isEmpty)
	}

	test("Strict unzipping of a valid ZIP file"){
		val src = FileIO.fromPath(TestUtils.getFileInTarget("blablaText.txt.zip").toPath)
		val resFut = src.via(singleEntryUnzipStrict).runFold(ByteString.empty)(_ ++ _)
		assert(Await.result(resFut, 2.seconds).utf8String === "blablaText\n")
	}

	def testStrictFailure(title: String, src: Source[ByteString, ?], expectedMsg: String) =
		test(s"Strict unzipping fails on $title"){
			val resFut = src.via(singleEntryUnzipStrict).runFold(ByteString.empty)(_ ++ _)
			val err = intercept[CpDataParsingException](Await.result(resFut, 2.seconds))
			assert(err.getMessage === expectedMsg)
		}

	import ZipValidator.Result.*
	testStrictFailure("empty stream", Source.empty, NoData.errorMessage.get)
	testStrictFailure("non-ZIP bytes", Source.single(ByteString("blablaText\n")), Invalid.errorMessage.get)
	testStrictFailure("too short input", Source.single(ByteString("PK")), Invalid.errorMessage.get)
	testStrictFailure("empty ZIP", Source(List(ByteString(0x50, 0x4B), ByteString(0x05, 0x06, 0, 0))), EmptyZip.errorMessage.get)
	testStrictFailure("spanned ZIP", Source.single(ZipValidator.parseHex("504B070800000000")), SpannedZip.errorMessage.get)
}
