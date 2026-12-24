package se.lu.nateko.cp.data

import ch.qos.logback.classic.spi.ILoggingEvent
import io.sentry.Hint
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.TypeCheckHint

object SentrySetup:

  def init(config: CpdataConfig): Unit =
    init(config.sentry.backendDsn)

  def init(dsn: String): Unit =
    val trimmed = dsn.trim
    if trimmed.nonEmpty then
      Sentry.init { options =>
        options.setDsn(trimmed)
        options.setBeforeSend((event, hint) => beforeSend(event, hint))
      }

  /** Maps SLF4J fluent key/value pairs from the logback event to Sentry tags.
    * sentry-logback does not do this itself, but it puts the whole
    * ILoggingEvent into the hint.
    */
  private[data] def beforeSend(event: SentryEvent, hint: Hint): SentryEvent =
    val logEvent = hint.getAs(
      TypeCheckHint.SENTRY_SYNTHETIC_EXCEPTION,
      classOf[ILoggingEvent]
    )
    Option(logEvent).foreach { ev =>
      Option(ev.getKeyValuePairs).foreach { kvPairs =>
        kvPairs.forEach { kv =>
          Option(kv.key).foreach { key =>
            Option(kv.value).foreach { value =>
              event.setTag(key, value.toString)
            }
          }
        }
      }
    }
    event
