package xavier.pedro.suavez.ui.state

import java.net.URI
import java.net.URLDecoder
import xavier.pedro.suavez.data.repository.HouseRepository

/**
 * Monta e interpreta links de convite de casa para App Links (HTTPS) e fallback `suavez://`.
 */
object InviteDeepLink {

    const val HTTPS_HOST = "suavez-b5a1e.web.app"
    const val CUSTOM_SCHEME = "suavez"
    const val PATH_JOIN = "/entrar"
    const val QUERY_CODE = "codigo"

    fun buildInviteUrl(code: String): String {
        val normalized = HouseRepository.normalizeInviteCode(code)
        return "https://$HTTPS_HOST$PATH_JOIN?$QUERY_CODE=$normalized"
    }

    fun extractInviteCode(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase()
        val path = uri.path.orEmpty()

        val isSupported = when (scheme) {
            "https", "http" -> host == HTTPS_HOST && path.startsWith(PATH_JOIN)
            CUSTOM_SCHEME -> host == "entrar"
            else -> false
        }
        if (!isSupported) return null

        val rawQuery = uri.rawQuery ?: return null
        val rawCode = rawQuery.split('&')
            .asSequence()
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val key = URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8.name())
                if (key == QUERY_CODE || key == "code") {
                    URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
                } else {
                    null
                }
            }
            .firstOrNull()
            ?: return null

        val normalized = HouseRepository.normalizeInviteCode(rawCode)
        return normalized.takeIf { HouseRepository.isValidInviteCode(it) }
    }
}
