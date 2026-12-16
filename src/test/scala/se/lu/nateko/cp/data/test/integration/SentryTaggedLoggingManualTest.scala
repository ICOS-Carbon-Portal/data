package se.lu.nateko.cp.data.test.integration

import io.sentry.Sentry
import se.lu.nateko.cp.data.SentrySetup
import se.lu.nateko.cp.data.utils.StructuredLogging

import scala.concurrent.duration.*

/** Manual integration test for tagged log capture in Sentry.
  *
  * This is a plain `main`, not a ScalaTest suite, so `sbt test` and CI do not
  * run it. It sends one ERROR through the logback `SentryAppender` using
  * `StructuredLogging.logError` and expects a real, external Sentry DSN in the
  * `SENTRY_TEST_DSN` environment variable. No local capture server is used.
  *
  * Run:
  * {{{
  * SENTRY_TEST_DSN='https://<key>@<host>/<project-id>' \
  *   sbt -batch 'data/Test/runMain se.lu.nateko.cp.data.test.integration.SentryTaggedLoggingManualTest'
  * }}}
  *
  * Then find the event in the Sentry UI by the token printed by the test, open
  * its Tags tab and check that every expected tag is present.
  */
object SentryTaggedLoggingManualTest extends StructuredLogging:

  private val DsnEnvVar = "SENTRY_TEST_DSN"

  def main(args: Array[String]): Unit =
    val dsn = sys.env.get(DsnEnvVar).map(_.trim).filter(_.nonEmpty).getOrElse {
      System.err.println(
        s"Missing external Sentry DSN. Set $DsnEnvVar, for example:\n" +
          s"  $DsnEnvVar='https://<key>@<host>/<project-id>' " +
          "sbt -batch 'data/Test/runMain se.lu.nateko.cp.data.test.SentryTaggedLoggingManualTest'"
      )
      sys.exit(1)
    }

    val token =
      s"sentry-tagged-log-${java.util.UUID.randomUUID().toString.take(8)}"
    val message = s"Manual Sentry tagged-log test [$token]"
    val listOfTags: Seq[Seq[(String, Object)]] = Seq(
      Seq(
        "station" -> "SE-Htm",
        "file" -> "SE-Htm_fluxes_2015-01-01_CP_flag.txt",
        "source" -> "Live",
        "testToken" -> token
      ),
      Seq(
        "station" -> "SE-Htm",
        "file" -> "SE-Htm_fluxes_2015-01-01_CP_flag.txt",
        "source" -> "Retry",
        "testToken" -> token
      ),
      Seq(
        "station" -> "OT-Stn",
        "file" -> "Some_other_file.txt",
        "source" -> "Live",
        "testToken" -> token
      ),
      Seq(
        "station" -> "OT-Stn",
        "file" -> "Some_other_file.txt",
        "source" -> "Retry",
        "testToken" -> token
      ),
    )
    def error(moreMsg: String) =
      TestSentryException(
        s"Injected exception for the tagged-log test [$token] - $moreMsg"
      )

    try
      SentrySetup.init(dsn)


      Sentry.flush(10.seconds.toMillis)

      println("Sent multiple tagged ERROR log record to Sentry.")
      println(s"  Token:    $token")

      listOfTags.zipWithIndex.foreach((tags,i) =>
        logError(message, error(i.toString), tags*)
        println(s"  Expected tags $i:")
        tags.foreach { case (key, value) =>
          println(s"    $key = $value")
        }
      )
      println()
      println("Now check the Sentry UI yourself:")
      println(
        s"  1. Find the event by searching for '$token' (or open the latest issue)."
      )
      println("  2. Open the event's Tags tab.")
      println(
        "  3. Confirm that every expected tag above is present with the printed values."
      )
    finally
      Sentry.flush(10.seconds.toMillis)
      Sentry.close()

case class TestSentryException(msg: String) extends Exception(msg)
