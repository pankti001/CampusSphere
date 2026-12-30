package com.campussphere.app.data.remote.api

import com.campussphere.app.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import java.util.concurrent.TimeUnit

object RetrofitClient {
    /** The free online server sleeps when nobody uses it and needs about a minute to wake up; the laptop server never does. */
    private val answerSeconds = if (BuildConfig.DEBUG) 30L else 100L

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(answerSeconds, TimeUnit.SECONDS)
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.BASIC
                })
            }
        }
        .build()

    private val retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        .client(client)
        .addConverterFactory(ScalarsConverterFactory.create())
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    fun <T> createService(serviceClass: Class<T>): T = retrofit.create(serviceClass)

    /** For the long-lived chat stream: the server sends a keep-alive line every 20 s, so 60 s of silence means it dropped. */
    val streamClient: OkHttpClient get() = client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
    val baseUrl: String get() = BuildConfig.API_BASE_URL
}
