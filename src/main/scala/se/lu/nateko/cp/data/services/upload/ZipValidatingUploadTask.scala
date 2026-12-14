package se.lu.nateko.cp.data.services.upload

import akka.stream.scaladsl.Sink
import akka.util.ByteString
import se.lu.nateko.cp.data.streams.ZipValidator

import scala.concurrent.ExecutionContext
import scala.concurrent.Future


class ZipValidatingUploadTask(using ExecutionContext) extends ValidatingUploadTask(ZipValidator):

	override def validateResult(result: ZipValidator.Result) =
		result.errorMessage.fold[UploadTaskResult](DummySuccess)(failure)

end ZipValidatingUploadTask
