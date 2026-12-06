package uk.co.aaronburt.satellite.reporter

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant

/** Lets a [mockwebserver3.MockWebServer] play [home], so Robolectric tests can use the same model as the JVM ones. */
internal class FakeHomeAssistantDispatcher(
    private val home: FakeHomeAssistant,
    /** Called with each request before it is answered; a status it returns replaces the model's answer. */
    private val intercept: (RecordedRequest) -> Int? = { null }
) : Dispatcher() {

    override fun dispatch(request: RecordedRequest): MockResponse {
        val method = request.method
        val path = request.url.encodedPath
        val authorization = request.headers["Authorization"]
        val body = request.body?.utf8().orEmpty()
        intercept(request)?.let {
            home.record(method, path, authorization, body)
            return MockResponse.Builder().code(it).build()
        }
        val reply = home.handle(method, path, authorization, body)
        return MockResponse.Builder()
            .code(reply.status)
            .body(reply.body)
            .addHeader("Content-Type", "application/json")
            .build()
    }
}
