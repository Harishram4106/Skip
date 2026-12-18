package com.example

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.data.ApiResult
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException

/** False when the app was built without a client ID; the button is then left out. */
val isGoogleSignInAvailable: Boolean get() = BuildConfig.GOOGLE_CLIENT_ID.isNotBlank()

/**
 * Shows Google's account picker and returns a token for the server to check.
 * Null if the person closed it. [activity] must be an activity, which the picker sits on.
 */
suspend fun requestGoogleToken(activity: Context): ApiResult<String>? {
  val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_CLIENT_ID).build()
  return try {
    val credential = CredentialManager.create(activity)
      .getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
      .credential
    if (credential is CustomCredential &&
      credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
    ) {
      ApiResult.Success(GoogleIdTokenCredential.createFrom(credential.data).idToken)
    } else {
      ApiResult.Error("Google sign-in failed. Please try again")
    }
  } catch (e: GetCredentialCancellationException) {
    null
  } catch (e: NoCredentialException) {
    ApiResult.Error("Add a Google account to this phone first, in its Settings")
  } catch (e: GetCredentialException) {
    ApiResult.Error("Google sign-in failed. Please try again")
  } catch (e: GoogleIdTokenParsingException) {
    ApiResult.Error("Google sign-in failed. Please try again")
  }
}
