package se.lu.nateko.cp.data.services.etcfacade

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
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.FiniteDuration
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*

class FacadeServiceTests extends AnyFunSpec {

  private val raceRunCount = 10

  private val fileName = "FA-Lso_BM_20180412_L01_F01.csv"
  private val contentA = "upload A content\n"
  private val contentB = "upload B content\n"
  private val bytesA = ByteString(contentA, StandardCharsets.UTF_8)
  private val bytesB = ByteString(contentB, StandardCharsets.UTF_8)
  private val hashA = sha256(contentA)
  private val hashB = sha256(contentB)

  describe("concurrent uploads with the same EtcFilename") {
    for run <- 1 to raceRunCount do
      it(
        s"uploads only content whose hash matches the registered metadata, whichever upload wins (run $run of $raceRunCount)"
      ) {
        runUploadRace(run)
      }

    it(
      "reports an unexpected failure of one racing upload without preventing the other from uploading"
    ) {
      runUploadWithUnexpectedFailure()
    }

    it(
      "cleans up the snapshot of a superseded upload"
    ) {
      runSupersededUpload()
    }

    it(
      "keeps the staged content when an upload fails before the object source is created"
    ) {
      runUploadFailureBeforeObjectSource()
    }

    it(
      "leaves the snapshot of a failed registration where RetryLogic can find it"
    ) {
      runRetryableSnapshotAfterRegistrationFailure()
    }

    it(
      "keeps a newer staged file instead of restoring a failed snapshot over it"
    ) {
      runRestoreOverNewerStagedFile()
    }
  }

  private def runUploadRace(run: Int): Unit = withTestContext() { test =>
    import test.*

    // Two separate parses, as two separate HTTP requests would do.
    assert(fnA == fnB)
    assert(fnA ne fnB)
    // BM is not packaged into a daily archive, so the debouncer is not involved.
    assert(fnA.toDaily.isEmpty)
    assert(hashA != hashB)

    // Two uploads of the same EtcFilename with different content race.
    // Alternate which body is held back so the runs cover both staging orders:
    // odd runs stage B first and A last, even runs stage A first and B last.
    // Either upload may win, so the test does not assert an ordering: it only
    // requires that whatever is registered and uploaded is self-consistent.
    val holdA = run % 2 == 1
    val (stagedHeld, stagedOther) =
      if holdA then
        (stage(fnA, contentA, bodyGate.future), stage(fnB, contentB))
      else (stage(fnB, contentB, bodyGate.future), stage(fnA, contentA))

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

    awaitUntil("the station folder is empty after the race") {
      filesIn(facade.getStationFolder(fnA.station)).isEmpty
    }

    // A superseded attempt may legitimately be reported, but any other upload
    // error means the race was not handled cleanly.
    val errorLog = stagingFolder.resolve("errorLog.txt")
    if Files.exists(errorLog) then
      assert(
        !Files.readString(errorLog).contains("Error while uploading"),
        s"unexpected upload error logged during the race: ${Files.readString(errorLog)}"
      )
  }

  private def runUploadWithUnexpectedFailure(): Unit =
    val fault = uploadFaultOn(hashA, "injected upload failure")
    withTestContext(List(fault)) { test =>
      import test.*

      // A stages successfully and reaches its internal upload, where it is held
      // back. Getting that far means it has already snapshotted the staged file.
      Await.result(stage(fnA, contentA), 10.seconds)
      Await.result(fault.whenReached, 10.seconds)

      // B stages the same EtcFilename over the now-consumed target and uploads
      // successfully while A is still in flight.
      Await.result(stage(fnB, contentB), 10.seconds)

      awaitUntil("B's upload completes") {
        uploadedBytes.contains(hashB)
      }

      assert(
        !uploadedBytes.contains(hashA),
        "the failing upload must not be recorded as successful"
      )
      assert(
        uploadedBytes(hashB) == bytesB,
        "the successful upload must contain B's content"
      )
      assert(
        sha256(uploadedBytes(hashB)) === hashB,
        "the successful upload must hash to B's registered hash"
      )

      // Release A's injected failure only after B has succeeded.
      fault.fail()
      awaitUntil("A's unexpected upload failure is logged") {
        val errorLog = stagingFolder.resolve("errorLog.txt")
        Files
          .exists(errorLog) && Files.readString(errorLog).contains(fnA.toString)
      }

      assert(
        uploadedBytes.keySet === Set(hashB),
        "only B's content may be uploaded"
      )
      assert(
        registrations.map(_.hashSum).toSet === Set(hashA, hashB),
        "both racing uploads should have reached metadata registration"
      )
      assert(
        Files.exists(facade.getObjectSource(fnA.station, hashA)),
        "the object source of the failed upload must remain available for retry"
      )
      awaitUntil("the successful upload consumes its object source") {
        !Files.exists(facade.getObjectSource(fnB.station, hashB))
      }
    }

  private def runSupersededUpload(): Unit = withTestContext() { test =>
    import test.*

    val target = facade.getFilePath(fnA)
    Files.createDirectories(target.getParent)
    Files.write(target, bytesA.toArray)

    // The first attempt consumes the target and uploads A successfully.
    Await.result(
      facade.performUpload(target, fnA, forceDaily = false),
      10.seconds
    )

    // The second attempt finds the target already consumed. It is treated as a
    // benign superseded operation, but its empty snapshot must still be removed.
    Await.result(
      facade.performUpload(target, fnA, false),
      10.seconds
    )

    awaitUntil("the superseded attempt is logged") {
      val errorLog = stagingFolder.resolve("errorLog.txt")
      Files.exists(errorLog) &&
      Files.readString(errorLog).contains("Multiple attempts to upload")
    }

    assert(
      uploadedBytes.keySet === Set(hashA),
      "only the first attempt should have uploaded content"
    )
    assert(
      !Files.exists(target),
      "the superseded attempt must not recreate the target"
    )

    val errorLog = Files.readString(stagingFolder.resolve("errorLog.txt"))
    assert(
      !errorLog.contains("Error while uploading"),
      s"the superseded attempt must not be reported as an unexpected failure: $errorLog"
    )

    awaitUntil("the superseded snapshot is removed") {
      filesIn(facade.getStationFolder(fnA.station)).isEmpty
    }
  }

  private def runUploadFailureBeforeObjectSource(): Unit =
    val fault =
      registrationFaultOn(hashA, "injected registration failure")
    withTestContext(List(fault)) { test =>
      import test.*

      // A snapshots the staged file and reaches metadata registration, where it
      // is held back before it can create the object source.
      Await.result(stage(fnA, contentA), 10.seconds)
      Await.result(fault.whenReached, 10.seconds)

      // B stages the same EtcFilename over the consumed target and uploads fine.
      Await.result(stage(fnB, contentB), 10.seconds)
      awaitUntil("B's upload completes") {
        uploadedBytes.contains(hashB)
      }

      fault.fail()
      awaitUntil("A's registration failure is logged") {
        val errorLog = stagingFolder.resolve("errorLog.txt")
        Files.exists(errorLog) &&
        Files.readString(errorLog).contains(fnA.toString) &&
        Files.readString(errorLog).contains(fault.error.getMessage)
      }

      assert(
        !uploadedBytes.contains(hashA),
        "the failed upload must not be recorded as successful"
      )
      assert(
        uploadedBytes(hashB) == bytesB,
        "the successful upload must contain B's content"
      )
      assert(
        registrations.map(_.hashSum).toSet === Set(hashA, hashB),
        "both racing uploads should have reached metadata registration"
      )
      assert(
        !Files.exists(facade.getObjectSource(fnA.station, hashA)),
        "no object source should be created when registration fails"
      )

      awaitUntil("only A's snapshot remains in staging") {
        val leftover = filesIn(facade.getStationFolder(fnA.station))
        leftover.size == 1 &&
        Files.readAllBytes(leftover.head).sameElements(bytesA.toArray)
      }
    }

  /** A registration failure is usually transient (e.g. the meta service is
    * down), so the snapshot must stay where RetryLogic looks for stuck files.
    * RetryLogic only retries names that EtcFilename.parse accepts, at the
    * canonical station path; a snapshot left under a temp name is invisible to
    * it (and to cleanupVeryOldFiles, which uses the same parser).
    */
  private def runRetryableSnapshotAfterRegistrationFailure(): Unit =
    val fault = registrationFaultOn(hashA, "injected registration failure")
    withTestContext(List(fault)) { test =>
      import test.*

      Await.result(stage(fnA, contentA), 10.seconds)
      Await.result(fault.whenReached, 10.seconds)
      fault.fail()

      awaitUntil("A's registration failure is logged") {
        val errorLog = stagingFolder.resolve("errorLog.txt")
        Files.exists(errorLog) &&
        Files.readString(errorLog).contains(fnA.toString) &&
        Files.readString(errorLog).contains(fault.error.getMessage)
      }

      val retryable = facade.getFilePath(fnA)
      assert(
        Files.exists(retryable),
        s"the snapshot must be at $retryable for RetryLogic to retry it, " +
          s"but staging contains: ${filesIn(facade.getStationFolder(fnA.station)).map(_.getFileName)}"
      )
      assert(
        Files.readAllBytes(retryable).sameElements(bytesA.toArray),
        "the snapshot at the retryable path must contain A's content"
      )
    }

  /** Restoring a failed snapshot must not overwrite a file staged after the
    * snapshot was claimed; that newer file owns the filename, and the stale
    * snapshot is dropped instead.
    */
  private def runRestoreOverNewerStagedFile(): Unit =
    val fault = registrationFaultOn(hashA, "injected registration failure")
    withTestContext(List(fault)) { test =>
      import test.*

      // A claims the staged file and parks before registration.
      Await.result(stage(fnA, contentA), 10.seconds)
      Await.result(fault.whenReached, 10.seconds)

      // A newer content appears at the canonical path while A is parked. It is
      // written directly, without triggering its own upload, so that it is
      // guaranteed to still be there when A's failure is released.
      val newerStaged = facade.getFilePath(fnB)
      Files.createDirectories(newerStaged.getParent)
      Files.write(newerStaged, bytesB.toArray)

      fault.fail()

      awaitUntil("A's registration failure is logged") {
        val errorLog = stagingFolder.resolve("errorLog.txt")
        Files.exists(errorLog) &&
        Files.readString(errorLog).contains(fnA.toString) &&
        Files.readString(errorLog).contains(fault.error.getMessage)
      }

      assert(
        Files.readAllBytes(newerStaged).sameElements(bytesB.toArray),
        "the newer staged file must not be overwritten by the failed snapshot"
      )
      assert(
        filesIn(facade.getStationFolder(fnA.station)) == List(newerStaged),
        "the stale snapshot must be deleted instead of being restored"
      )
      assert(
        !uploadedBytes.contains(hashA),
        "the failed upload must not be recorded as successful"
      )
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

  private def filesIn(folder: Path): List[Path] =
    if !Files.isDirectory(folder) then Nil
    else
      val children = Files.list(folder)
      try children.iterator().asScala.toList
      finally children.close()

  private def deleteRecursively(path: Path): Unit =
    if Files.isDirectory(path) then
      val children = Files.list(path)
      try
        children.iterator().forEachRemaining(child => deleteRecursively(child))
      finally children.close()
    Files.deleteIfExists(path)

  private enum FaultTarget:
    case Upload, Registration

  /** Describes an operation to fail on purpose. The operation signals
    * `signalReached()` when it arrives at the fault point and parks there; it
    * then fails with `error` once `fail()` is called.
    */
  private case class Fault(
      target: FaultTarget,
      hash: Sha256Sum,
      error: Throwable
  ):

    private val reachedPromise = Promise[Unit]()
    private val releasePromise = Promise[Unit]()

    /** Completes when the faulty operation has arrived at the fault point and
      * parked there.
      */
    def whenReached: Future[Unit] = reachedPromise.future

    /** Signals that the faulty operation has arrived at the fault point. */
    def signalReached(): Unit = reachedPromise.trySuccess(())

    /** Lets the parked operation fail with `error`. */
    def fail(): Unit = releasePromise.success(())

    /** Fails with `error` once the fault has been released. */
    def failWhenReleased(using ExecutionContext): Future[Nothing] =
      releasePromise.future.flatMap(_ => Future.failed(error))

  private def uploadFaultOn(hash: Sha256Sum, message: String): Fault =
    Fault(FaultTarget.Upload, hash, new RuntimeException(message))

  private def registrationFaultOn(hash: Sha256Sum, message: String): Fault =
    Fault(FaultTarget.Registration, hash, new RuntimeException(message))

  private def withTestContext(faults: List[Fault] = Nil)(
      body: TestContext => Unit
  ): Unit =
    val test = new TestContext(faults)
    try body(test)
    finally test.close()

  /** Everything one test needs to drive a pair of concurrent uploads with the
    * same EtcFilename, including temporary folders and stubs. Call close() when
    * done.
    */
  private class TestContext(faults: List[Fault]) {
    val system = ActorSystem(
      "FacadeServiceTests-" + java.util.UUID.randomUUID().toString
    )
    given Materializer = SystemMaterializer(system).materializer

    val stagingFolder = Files.createTempDirectory("etc-facade-staging")
    val uploadFolder = Files.createTempDirectory("etc-facade-upload")

    val fnA = EtcFilename.parse(fileName).get
    val fnB = EtcFilename.parse(fileName).get

    val bodyGate = Promise[Unit]()
    val registeredA = Promise[Unit]()
    val registeredB = Promise[Unit]()
    val registrations = mutable.Buffer.empty[EtcUploadMetadata]
    val uploadedBytes = TrieMap.empty[Sha256Sum, ByteString]

    private val metaClient = new RecordingMetaClient
    private val uploadService = new StubUploadService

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

    def stage(
        fn: EtcFilename,
        content: String,
        gate: Future[Unit] = Future.unit
    ): Future[Done] =
      Source
        .future(gate)
        .map(_ => ByteString(content, StandardCharsets.UTF_8))
        .runWith(facade.getFileSink(fn, Md5Sum.ofStringBytes(content)))

    def close(): Unit = {
      Await.result(system.terminate(), 10.seconds)
      deleteRecursively(stagingFolder)
      deleteRecursively(uploadFolder)
    }

    private def matchingFault(
        target: FaultTarget,
        hash: Sha256Sum
    ): Option[Fault] =
      faults.find(f => f.target == target && f.hash == hash)

    /** Meta client stub that records registrations and signals A's and B's
      * hashes.
      */
    private class RecordingMetaClient
        extends MetaClient(
          MetaServiceConfig("http://localhost:12345", "/sparql", "/upload")
        )(using
          TestContext.this.system,
          Map.empty[Envri, EnvriConfig]
        ) {

      override def registerEtcUpload(meta: EtcUploadMetadata): Future[Done] =
        record(meta)
        matchingFault(FaultTarget.Registration, meta.hashSum) match
          case Some(fault) =>
            fault.signalReached()
            fault.failWhenReleased(using dispatcher)
          case None =>
            Future.successful(Done)

      private def record(meta: EtcUploadMetadata): Unit = synchronized {
        registrations += meta
        if meta.hashSum == hashA then registeredA.trySuccess(())
        if meta.hashSum == hashB then registeredB.trySuccess(())
      }
    }

    /** UploadService stub that keeps the bytes it was asked to upload, keyed by
      * the object hash, and reports a successful upload result. When a matching
      * Fault targets the upload, the requested sink fails instead.
      */
    private class StubUploadService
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
          metaClient
        ) {

      override def getEtcSink(
          hash: Sha256Sum
      ): Future[UploadService.DataObjectSink] =
        matchingFault(FaultTarget.Upload, hash) match
          case Some(fault) =>
            fault.signalReached()
            fault.failWhenReleased(using metaClient.dispatcher)
          case None =>
            Future.successful(
              Sink
                .fold[ByteString, ByteString](ByteString.empty)(_ ++ _)
                .mapMaterializedValue { contentFut =>
                  contentFut.map { content =>
                    uploadedBytes.put(hash, content)
                    UploadResult(Seq(UploadCompletionSuccess("stub")))
                  }(using metaClient.dispatcher)
                }
            )
    }
  }
}
