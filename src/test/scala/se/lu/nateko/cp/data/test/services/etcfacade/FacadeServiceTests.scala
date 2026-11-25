package se.lu.nateko.cp.data.test.services.etcfacade

import akka.Done
import akka.actor.ActorSystem
import akka.stream.Materializer
import akka.stream.SystemMaterializer
import akka.stream.scaladsl.Sink
import akka.stream.scaladsl.Source
import akka.util.ByteString
import eu.icoscp.envri.Envri
import org.scalatest.funspec.AnyFunSpec
import se.lu.nateko.cp.data.B2SafeConfig
import se.lu.nateko.cp.data.CredentialsConfig
import se.lu.nateko.cp.data.EtcFacadeConfig
import se.lu.nateko.cp.data.IRODSConfig
import se.lu.nateko.cp.data.MetaServiceConfig
import se.lu.nateko.cp.data.NetCdfConfig
import se.lu.nateko.cp.data.UploadConfig
import se.lu.nateko.cp.data.api.MetaClient
import se.lu.nateko.cp.data.services.etcfacade.EtcFilename
import se.lu.nateko.cp.data.services.etcfacade.FacadeService
import se.lu.nateko.cp.data.services.upload.UploadCompletionSuccess
import se.lu.nateko.cp.data.services.upload.UploadResult
import se.lu.nateko.cp.data.services.upload.UploadService
import se.lu.nateko.cp.meta.core.crypto.Md5Sum
import se.lu.nateko.cp.meta.core.crypto.Sha256Sum
import se.lu.nateko.cp.meta.core.data.EnvriConfig
import se.lu.nateko.cp.meta.core.etcupload.EtcUploadMetadata
import se.lu.nateko.cp.meta.core.etcupload.StationId

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeoutException
import scala.collection.concurrent.TrieMap
import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.FiniteDuration
import scala.concurrent.duration.DurationInt

class FacadeServiceTests extends AnyFunSpec {

  private val raceRunCount = 10

  describe("concurrent uploads with the same EtcFilename") {
    for run <- 1 to raceRunCount do
      it(
        s"uploads only content whose hash matches the registered metadata, whichever upload wins (run $run of $raceRunCount)"
      ) {
        runUploadRace(run)
      }
  }

  private def runUploadRace(run: Int): Unit = {

    val system = ActorSystem(
      "FacadeServiceTests-" + java.util.UUID.randomUUID().toString
    )
    given Materializer = SystemMaterializer(system).materializer
    val stagingFolder = Files.createTempDirectory("etc-facade-staging")
    val uploadFolder = Files.createTempDirectory("etc-facade-upload")

    try {
      val fileName = "FA-Lso_BM_20180412_L01_F01.csv"

      // Two separate parses, as two separate HTTP requests would do.
      val fnA = EtcFilename.parse(fileName).get
      val fnB = EtcFilename.parse(fileName).get
      assert(fnA == fnB)
      assert(fnA ne fnB)
      // BM is not packaged into a daily archive, so the debouncer is not involved.
      assert(fnA.toDaily.isEmpty)

      val contentA = "upload A content\n"
      val contentB = "upload B content\n"
      val bytesA = ByteString(contentA, StandardCharsets.UTF_8)
      val bytesB = ByteString(contentB, StandardCharsets.UTF_8)
      val hashA = sha256(contentA)
      val hashB = sha256(contentB)
      assert(hashA != hashB)

      val registrations = mutable.Buffer.empty[EtcUploadMetadata]
      val bodyGate = Promise[Unit]()
      val registeredA = Promise[Unit]()
      val registeredB = Promise[Unit]()
      val uploadedBytes = TrieMap.empty[Sha256Sum, ByteString]

      val metaClient = new RecordingMetaClient(
        hashA,
        hashB,
        registeredA,
        registeredB,
        registrations
      )(using system)

      val uploadService =
        new StubUploadService(metaClient, uploadFolder, uploadedBytes)

      val testStation = StationId.unapply("DE-Gat").get
      val facade = new FacadeService(
        EtcFacadeConfig(
          stagingFolder.toString,
          "test-secret",
          Map.empty,
          testStation
        ),
        uploadService
      )

      // Two uploads of the same EtcFilename with different content race.
      // Alternate which body is held back so the runs cover both staging orders:
      // odd runs stage B first and A last, even runs stage A first and B last.
      // Either upload may win, so the test does not assert an ordering: it only
      // requires that whatever is registered and uploaded is self-consistent.
      val sinkA =
        facade.getFileSink(fnA, Md5Sum.ofStringBytes(contentA))
      val sinkB =
        facade.getFileSink(fnB, Md5Sum.ofStringBytes(contentB))

      val holdA = run % 2 == 1
      val (stagedHeld, stagedOther) =
        if holdA then
          (
            Source
              .future(bodyGate.future)
              .flatMapConcat(_ => Source.single(bytesA))
              .runWith(sinkA),
            Source.single(bytesB).runWith(sinkB)
          )
        else
          (
            Source
              .future(bodyGate.future)
              .flatMapConcat(_ => Source.single(bytesB))
              .runWith(sinkB),
            Source.single(bytesA).runWith(sinkA)
          )

      Await.result(stagedOther, 10.seconds)

      // Release the held body last, so its content is the last one staged.
      bodyGate.success(())
      Await.result(stagedHeld, 10.seconds)

      // The sink futures only cover staging. Uploads are triggered from their
      // completion callbacks, so give them a bounded chance to register first.
      // A superseded upload may legitimately never register.
      try Await.result(registeredA.future, 2.seconds)
      catch case _: TimeoutException => ()
      try Await.result(registeredB.future, 2.seconds)
      catch case _: TimeoutException => ()

      // Wait until every registration has its corresponding upload recorded.
      awaitUntil("every registered upload has completed") {
        uploadedBytes.nonEmpty &&
        registrations.forall(meta => uploadedBytes.contains(meta.hashSum))
      }

      assert(
        uploadedBytes.keySet === registrations.map(_.hashSum).toSet,
        "every uploaded object must have been registered, and vice versa"
      )
      assert(
        uploadedBytes.keySet.subsetOf(Set(hashA, hashB)),
        "only A's or B's content may be uploaded"
      )

      uploadedBytes.foreach { (hash, bytes) =>
        assert(
          sha256(bytes) === hash,
          s"uploaded content does not hash to the registered hash $hash"
        )
        assert(
          bytes == bytesA || bytes == bytesB,
          "uploaded content must be either A's or B's content"
        )
      }
    } finally {
      Await.result(system.terminate(), 10.seconds)
      deleteRecursively(stagingFolder)
      deleteRecursively(uploadFolder)
    }
  }

  private def awaitUntil(
      description: String,
      timeout: FiniteDuration = 10.seconds
  )(
      condition: => Boolean
  ): Unit =
    val deadline = System.nanoTime() + timeout.toNanos
    while !condition && System.nanoTime() < deadline do Thread.sleep(25)
    assert(condition, s"Timed out waiting until $description")

  private def sha256(content: String): Sha256Sum =
    sha256(ByteString(content, StandardCharsets.UTF_8))

  private def sha256(bytes: ByteString): Sha256Sum =
    val digest = MessageDigest.getInstance("SHA-256")
    Sha256Sum(digest.digest(bytes.toArray))

  private def deleteRecursively(path: Path): Unit =
    if Files.isDirectory(path) then
      val children = Files.list(path)
      try
        children.iterator().forEachRemaining(child => deleteRecursively(child))
      finally children.close()
    Files.deleteIfExists(path)

  /** Meta client stub that records registrations and signals A's and B's
    * hashes.
    */
  private class RecordingMetaClient(
      hashA: Sha256Sum,
      hashB: Sha256Sum,
      registeredA: Promise[Unit],
      registeredB: Promise[Unit],
      registrations: mutable.Buffer[EtcUploadMetadata]
  )(using system: ActorSystem)
      extends MetaClient(
        MetaServiceConfig("http://localhost:12345", "/sparql", "/upload")
      )(using
        system,
        Map.empty[Envri, EnvriConfig]
      ) {

    override def registerEtcUpload(meta: EtcUploadMetadata): Future[Done] =
      record(meta)
      Future.successful(Done)

    private def record(meta: EtcUploadMetadata): Unit = synchronized {
      registrations += meta
      if meta.hashSum == hashA then registeredA.trySuccess(())
      if meta.hashSum == hashB then registeredB.trySuccess(())
    }
  }

  /** UploadService stub that keeps the bytes it was asked to upload, keyed by
    * the object hash, and reports a successful upload result.
    */
  private class StubUploadService(
      meta: MetaClient,
      uploadFolder: Path,
      uploadedBytes: TrieMap[Sha256Sum, ByteString]
  )(using Materializer)
      extends UploadService(
        UploadConfig(
          folder = uploadFolder.toString,
          readonlyFolder = None,
          b2safe = B2SafeConfig("", "", "", "", dryRun = true),
          irods = IRODSConfig(
            "http://localhost:12345",
            "",
            "",
            "/tmp",
            None,
            dryRun = true
          ),
          dlReporter = CredentialsConfig("", ""),
          admins = Seq.empty
        ),
        NetCdfConfig(
          uploadFolder.toString,
          None,
          Seq.empty,
          Seq.empty,
          Seq.empty,
          1
        ),
        meta
      ) {

    override def getEtcSink(
        hash: Sha256Sum
    ): Future[UploadService.DataObjectSink] =
      Future.successful(
        Sink
          .fold[ByteString, ByteString](ByteString.empty)(_ ++ _)
          .mapMaterializedValue { contentFut =>
            contentFut.map { content =>
              uploadedBytes.put(hash, content)
              UploadResult(Seq(UploadCompletionSuccess("stub")))
            }(using meta.dispatcher)
          }
      )
  }
}
