package se.lu.nateko.cp.data.utils

import org.slf4j.LoggerFactory

trait StructuredLogging {
  lazy val logger = LoggerFactory.getLogger(getClass()) // for generic use

  def logError(message: String, err: Throwable, tags: (String, Object)*): Unit = 
    tags.foldLeft(logger.atError){ case (loggerAcc, (k,v)) =>
        loggerAcc.addKeyValue(k,v)
    }.log(message, err)
}
