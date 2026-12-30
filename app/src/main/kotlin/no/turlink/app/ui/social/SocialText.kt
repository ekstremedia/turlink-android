package no.turlink.app.ui.social

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.social.FriendAction
import no.turlink.app.social.FriendsNoticeKind
import no.turlink.app.social.ShareNotice

/** The language tag of the app's own words now (`nb`, `nn`, `en` or `es`), as the number format and the site's page prefix want it. */
@Composable
internal fun appLanguage(): String = AppLocale.of(LocalConfiguration.current).tag

/**
 * The words of the social screens, chosen by what the models decided. The server's own text keys are translated here, once: the screens
 * never show a key, and a key they do not know says the plain "something went wrong" and never the server's text.
 */
internal object SocialText {
    /** The words a refusal key of the friend form stands for. */
    @StringRes
    fun fieldError(key: String?): Int =
        when (key) {
            "api.error.friend_unavailable" -> R.string.api_error_friend_unavailable
            "account.error.username_required" -> R.string.account_error_username_required
            "account.error.username_format" -> R.string.account_error_username_format
            "account.error.throttled" -> R.string.account_error_throttled
            else -> R.string.friends_failed
        }

    /** The status line after a press on a row; the same words for the keys the server may answer a row with. */
    @StringRes
    fun refusal(key: String): Int = fieldError(key)

    /** What was done to whom: the text takes the name as its one argument. */
    @StringRes
    fun done(kind: FriendsNoticeKind): Int =
        when (kind) {
            FriendsNoticeKind.REQUEST_SENT -> R.string.friends_request_sent
            FriendsNoticeKind.NOW_FRIENDS -> R.string.friends_now_friends
            FriendsNoticeKind.ALREADY -> R.string.friends_already
            FriendsNoticeKind.DECLINED -> R.string.friends_done_declined
            FriendsNoticeKind.CANCELLED -> R.string.friends_done_cancelled
            FriendsNoticeKind.REMOVED -> R.string.friends_done_removed
            FriendsNoticeKind.BLOCKED -> R.string.friends_done_blocked
            FriendsNoticeKind.UNBLOCKED -> R.string.friends_done_unblocked
        }

    /** A row's button. */
    @StringRes
    fun action(action: FriendAction): Int =
        when (action) {
            FriendAction.ACCEPT -> R.string.friends_accept
            FriendAction.DECLINE -> R.string.friends_decline
            FriendAction.CANCEL -> R.string.friends_cancel
            FriendAction.REMOVE -> R.string.friends_remove
            FriendAction.BLOCK -> R.string.friends_block
        }

    /** The test id of a row's button. */
    fun actionTag(
        action: FriendAction,
        id: Int,
    ): String = "friend-${action.name.lowercase()}-$id"

    /** The share sheet's status line. */
    @StringRes
    fun share(notice: ShareNotice): Int =
        when (notice) {
            ShareNotice.MADE -> R.string.share_sheet_made
            ShareNotice.WITHDRAWN -> R.string.share_sheet_withdrawn
            ShareNotice.FAILED -> R.string.share_sheet_failed
            ShareNotice.TOO_MANY -> R.string.account_error_throttled
            ShareNotice.RUNNING -> R.string.share_sheet_running
            ShareNotice.FRIENDS_MADE -> R.string.share_sheet_friends_made
            ShareNotice.CHANGED -> R.string.share_sheet_changed
            ShareNotice.NOT_FRIENDS -> R.string.share_sheet_not_friends
            ShareNotice.FRIEND_WITHDRAWN -> R.string.share_sheet_friend_withdrawn
            ShareNotice.FRIEND_NOT_MADE -> R.string.share_sheet_friend_not_made
            ShareNotice.FRIEND_NOT_CHANGED -> R.string.share_sheet_friend_not_changed
            ShareNotice.FRIEND_NOT_WITHDRAWN -> R.string.share_sheet_friend_not_withdrawn
            ShareNotice.NOT_WITHDRAWN -> R.string.share_sheet_not_withdrawn
            ShareNotice.UNCERTAIN -> R.string.share_sheet_uncertain
        }

    /** Whether a notice is an error (said in the error colour, `share-error`) or a note (`share-notice`). */
    fun isError(notice: ShareNotice): Boolean =
        when (notice) {
            ShareNotice.MADE, ShareNotice.WITHDRAWN, ShareNotice.FRIENDS_MADE, ShareNotice.CHANGED, ShareNotice.FRIEND_WITHDRAWN -> false
            else -> true
        }
}
