package dev.echo.player.data

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

internal fun fakeResponse(request: Request, code: Int, body: String, vararg headers: Pair<String, String>): Response =
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake").body(body.toResponseBody())
        .apply { headers.forEach { (name, value) -> header(name, value) } }.build()

/** A client that never reaches the network: [answer] is the server. */
internal fun fakeHttp(answer: (Request) -> Response): OkHttpClient =
    OkHttpClient.Builder().addInterceptor { chain -> answer(chain.request()) }.build()
