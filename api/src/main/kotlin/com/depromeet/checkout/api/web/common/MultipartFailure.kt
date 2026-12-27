package com.depromeet.checkout.api.web.common

import jakarta.servlet.ServletException
import org.apache.coyote.BadRequestException
import org.apache.tomcat.util.http.fileupload.FileUploadException
import org.apache.tomcat.util.http.fileupload.MultipartStream.MalformedStreamException
import org.springframework.web.multipart.MultipartException

/**
 * 파일을 받다가 난 실패가 보낸 쪽 탓인지 본다. Spring 은 본문이 깨진 것과 서버가 파일을 쓰지 못한 것을 같은 예외로 던져 원인으로 가른다.
 * 보낸 쪽 탓으로 아는 것만 고르고 나머지는 서버 탓으로 본다. 모르는 실패를 400 으로 답하면 우리 장애가 드러나지 않는다.
 */
internal fun MultipartException.isClientFault(): Boolean {
    val causes = generateSequence(cause) { it.cause }.toList()
    // 원인이 없으면 파일을 올리는 요청이 아닌 것이다.
    val root = causes.lastOrNull() ?: return true
    return causes.any {
        // 연결을 끊었거나 전송이 멈춤 · 본문이 깨짐 · 파일 이름이나 요청 형식이 잘못됨
        it is BadRequestException || it is MalformedStreamException || it is ServletException
    } ||
        // 구분 문자열이 없음. 서버가 쓰지 못한 실패는 이 예외 안에 I/O 예외가 원인으로 들어 있다.
        root is FileUploadException
}
