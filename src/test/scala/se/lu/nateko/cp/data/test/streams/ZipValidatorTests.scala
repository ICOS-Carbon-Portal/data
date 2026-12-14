package se.lu.nateko.cp.data.test.streams

import akka.actor.ActorSystem
import akka.stream.scaladsl.FileIO
import akka.stream.scaladsl.Source
import akka.util.ByteString
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import se.lu.nateko.cp.data.api.CpDataParsingException
import se.lu.nateko.cp.data.streams.ZipEntryFlow.singleEntryUnzip
import se.lu.nateko.cp.data.streams.ZipValidator
import se.lu.nateko.cp.data.streams.ZipValidator.*
import se.lu.nateko.cp.data.test.TestUtils

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

class ZipValidatorTests extends AnyFunSuite with BeforeAndAfterAll:
	import ZipValidator.Result.*

	private given system: ActorSystem = ActorSystem("ZipValidatorTests")
	val zipSink = assertFormat(using system.dispatcher)

	override def afterAll(): Unit =
		system.terminate()

	def testFile(
		testName: String, inputFile: String, expectedType: Result
	): Unit = test(testName) {
		val source = FileIO.fromPath(TestUtils.getFileInTarget(inputFile).toPath)
		val res = Await.result(source.runWith(zipSink), 2.seconds)

		assert(res === expectedType)
	}

	testFile("Valid zip file", "blablaText.txt.zip", Valid)
	testFile("Empty zip file", "empty.zip", EmptyZip)
	testFile("Invalid zip file", "fluxnet_hh.csv", Invalid)
	testFile("Spanned zip file", "spanned.zip", SpannedZip)

	test("No data") {
		val source = Source(Seq(ByteString.empty))
		val res = Await.result(source.runWith(zipSink), 2.seconds)

		assert(res === NoData)
	}

	test("Sparse stream"){
		val byteStrings = Vector(
			ByteString.empty,
			ByteString(0x50),
			ByteString.empty,
			ByteString(0x4B),
			ByteString.empty,
			ByteString(0x03),
			ByteString.empty,
			ByteString(0x04)
		)
		val source = Source(byteStrings)
		val res = Await.result(source.runWith(zipSink), 2.seconds)

		assert(res === Valid)
	}

	test("Error messages are defined for every result except Valid"){
		assert(Valid.errorMessage === None)
		assert(Invalid.errorMessage === Some("Not a ZIP file"))
		assert(NoData.errorMessage === Some("Empty file instead of a ZIP file"))
		assert(EmptyZip.errorMessage === Some("Rejecting upload because the file is an empty ZIP"))
		assert(SpannedZip.errorMessage === Some("Rejecting upload because the file appears to be a part of a multi-zip archive"))
	}

	// strict unzipping (unzipIfValid for new uploads) must agree with assertFormat on every input

	private val strictUnzip = unzipIfValid(singleEntryUnzip, isReingestion = false)

	private def runStrict(source: Source[ByteString, ?]) =
		Await.ready(source.via(strictUnzip).runFold(ByteString.empty)(_ ++ _), 2.seconds).value.get

	def testStrictFails(testName: String, source: => Source[ByteString, ?], expected: Result): Unit =
		test(s"Strict unzip rejects: $testName"){
			val err = intercept[CpDataParsingException](runStrict(source).get)
			assert(Some(err.getMessage) === expected.errorMessage)
		}

	private def fileSrc(name: String) = FileIO.fromPath(TestUtils.getFileInTarget(name).toPath)

	test("Strict unzip accepts a valid zip file"){
		assert(runStrict(fileSrc("blablaText.txt.zip")).get.utf8String === "blablaText\n")
	}

	testStrictFails("empty zip file", fileSrc("empty.zip"), EmptyZip)
	testStrictFails("non-zip file", fileSrc("fluxnet_hh.csv"), Invalid)
	testStrictFails("spanned zip file", fileSrc("spanned.zip"), SpannedZip)
	testStrictFails("no stream elements", Source.empty, NoData)
	testStrictFails("only empty stream elements", Source(Seq(ByteString.empty, ByteString.empty)), NoData)
	testStrictFails("fewer bytes than the signature", Source.single(ByteString(0x50, 0x4B)), Invalid)

	test("Strict unzip accepts a sparse stream with a valid signature"){
		// signature split byte by byte with empty chunks in between, followed by garbage:
		// passes validation, so the failure (if any) must come from the unzipper, not the validator
		val byteStrings = Vector(ByteString.empty, ByteString(0x50), ByteString.empty, ByteString(0x4B), ByteString.empty, ByteString(0x03), ByteString.empty, ByteString(0x04))
		runStrict(Source(byteStrings)).failed.foreach{err =>
			assert(!err.isInstanceOf[CpDataParsingException], err.getMessage)
		}
	}
