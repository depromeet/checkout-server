package com.depromeet.checkout.api.web.common

import jakarta.servlet.MultipartConfigElement
import org.apache.catalina.startup.Tomcat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.Bean
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.multipart.support.StandardServletMultipartResolver
import org.springframework.web.servlet.DispatcherServlet
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 파일 올리기 실패가 보낸 쪽 탓인지 서버 탓인지 가르는 검사. MockMvc 는 본문을 직접 풀지 않아 실제 Tomcat 으로 본다. */
@ExtendWith(OutputCaptureExtension::class)
class MultipartFailureTest {
    @TempDir
    lateinit var base: Path

    private lateinit var uploads: Path
    private val tomcat = Tomcat()

    @BeforeEach
    fun start() {
        uploads = base.resolve("uploads").createDirectory()
        val spring = AnnotationConfigWebApplicationContext().apply { register(UploadConfig::class.java) }
        tomcat.setBaseDir(base.toString())
        tomcat.setPort(0)
        val context = tomcat.addContext("", null)
        Tomcat.addServlet(context, "app", DispatcherServlet(spring)).apply {
            multipartConfigElement = MultipartConfigElement(uploads.toString())
            loadOnStartup = 1
            addMapping("/")
        }
        tomcat.start()
    }

    @AfterEach
    fun stop() {
        tomcat.stop()
        tomcat.destroy()
    }

    @Test
    fun `올린 파일을 받으면 200 이다`() {
        assertEquals(200, upload(BODY))
    }

    @Test
    fun `서버가 임시 폴더에 파일을 쓰지 못하면 500 이고 ERROR 로 남긴다`(output: CapturedOutput) {
        uploads.deleteExisting()

        assertEquals(500, upload(BODY))

        val line = output.out.lines().single { "[INTERNAL_ERROR]" in it }
        assertTrue("ERROR" in line, line)
    }

    @Test
    fun `파일을 쓰다가 실패해도 500 이다`() {
        val folder = uploads.toFile()
        folder.setWritable(false)
        try {
            // 권한 검사를 받지 않는 사용자(root)로 돌면 쓰기가 막히지 않는다.
            assumeFalse(Files.isWritable(uploads))
            assertEquals(500, upload(BODY))
        } finally {
            folder.setWritable(true)
        }
    }

    @Test
    fun `본문이 파일 끝 표시 없이 끝나면 400 이고 WARN 으로 남긴다`(output: CapturedOutput) {
        assertEquals(400, upload(BODY.substringBefore("\r\n--$BOUNDARY--")))

        val line = output.out.lines().single { "[INVALID_INPUT]" in it }
        assertTrue("WARN" in line, line)
    }

    @Test
    fun `구분 문자열이 없는 요청은 400 이다`() {
        assertEquals(400, upload(BODY, contentType = "multipart/form-data"))
    }

    @Test
    fun `보내다가 연결을 끊으면 우리 장애로 남기지 않는다`(output: CapturedOutput) {
        Socket("localhost", tomcat.connector.localPort).use {
            it.getOutputStream().write(request(BODY.take(120), length = 100_000).toByteArray())
            it.getOutputStream().flush()
        }

        val deadline = System.nanoTime() + 5_000_000_000
        while ("API 요청이 실패했다" !in output.out && System.nanoTime() < deadline) Thread.sleep(20)
        val line = output.out.lines().single { "API 요청이 실패했다" in it }
        assertTrue("WARN" in line, line)
    }

    private fun upload(body: String, contentType: String = "multipart/form-data; boundary=$BOUNDARY"): Int =
        Socket("localhost", tomcat.connector.localPort).use {
            it.soTimeout = 10_000
            it.getOutputStream().write(request(body, contentType).toByteArray())
            it.getOutputStream().flush()
            it.getInputStream().bufferedReader().readLine().split(" ")[1].toInt()
        }

    private fun request(
        body: String,
        contentType: String = "multipart/form-data; boundary=$BOUNDARY",
        length: Int = body.length,
    ) = "POST /upload HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n" +
        "Content-Type: $contentType\r\nContent-Length: $length\r\n\r\n$body"

    @EnableWebMvc
    class UploadConfig {
        @Bean
        fun multipartResolver() = StandardServletMultipartResolver()

        @Bean
        fun controller() = UploadController()

        @Bean
        fun handler() = GlobalExceptionHandler()
    }

    @RestController
    class UploadController {
        @PostMapping("/upload")
        fun upload(@RequestPart file: MultipartFile) = mapOf("size" to file.size)
    }

    private companion object {
        const val BOUNDARY = "test-boundary"
        const val BODY = "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n" +
            "Content-Type: image/png\r\n\r\ncontent-of-the-file\r\n--$BOUNDARY--\r\n"
    }
}
