package com.example.network

import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST

/**
 * Blocking refresh endpoint used by the OkHttp [okhttp3.Authenticator].
 *
 * Separate from [SkipApiService] because authenticators run on OkHttp's thread
 * and must call synchronously - `suspend` functions can't be used there.
 */
interface TokenRefreshService {

    @POST("/refresh")
    fun refresh(@Body request: RefreshRequest): Call<RefreshResponse>
}
