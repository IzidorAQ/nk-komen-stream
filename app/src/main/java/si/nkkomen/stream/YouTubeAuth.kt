package si.nkkomen.stream

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.tasks.await

/**
 * Prijava v YouTube račun prek Google Play storitev (AuthorizationClient).
 * Ne potrebuje gesla ali skrivnosti v aplikaciji: Google preveri ime paketa in
 * SHA-1 podpisa (Android OAuth odjemalec v Google Cloud projektu).
 *
 * Ustvari se v onCreate (registrira ActivityResult launcher).
 */
class YouTubeAuth(private val activity: ComponentActivity) {

    private var pending: CompletableDeferred<AuthorizationResult?>? = null

    private val launcher = activity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        val result = if (res.resultCode == Activity.RESULT_OK) {
            runCatching { client().getAuthorizationResultFromIntent(res.data) }.getOrNull()
        } else null
        pending?.complete(result)
        pending = null
    }

    private fun client() = Identity.getAuthorizationClient(activity)

    /**
     * Vrne veljaven dostopni žeton. Prvič (ali ko dovoljenje poteče) pokaže
     * Googlov zaslon za izbiro računa/kanala in potrditev.
     * Vrže izjemo z razlago, če prijava ne uspe.
     */
    suspend fun token(): String {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(YOUTUBE_SCOPE)))
            .build()
        val first = try {
            client().authorize(request).await()
        } catch (e: Exception) {
            throw YouTubeException(
                "Prijava z Google ni uspela: ${e.message}\n\n" +
                    "Preveri, da je v Google Cloud projektu ustvarjen Android OAuth odjemalec " +
                    "(paket si.nkkomen.stream, SHA-1 iz README) in vklopljen YouTube Data API v3."
            )
        }
        val result = if (first.hasResolution()) {
            val pi = first.pendingIntent ?: throw YouTubeException("Prijava ni mogoča (ni zaslona za prijavo).")
            val d = CompletableDeferred<AuthorizationResult?>()
            pending = d
            launcher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            d.await() ?: throw YouTubeException("Prijava preklicana.")
        } else first
        return result.accessToken ?: throw YouTubeException("Google ni vrnil dostopnega žetona.")
    }

    companion object {
        const val YOUTUBE_SCOPE = "https://www.googleapis.com/auth/youtube"
    }
}

class YouTubeException(message: String) : Exception(message)
