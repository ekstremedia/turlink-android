package no.turlink.app.account

import androidx.annotation.StringRes
import no.turlink.app.R

/**
 * Every line the account screens can show about how an action went, as a string resource in the
 * four languages.
 *
 * The server answers text keys, not sentences (`docs/passkeys.md`); [forServerKey] is the one place
 * that knows them. A resource is named as its key with every `.` as `_` (`docs/map-screen.md`, "The
 * texts"), so `account.error.username_taken` is `account_error_username_taken`.
 */
enum class AccountMessage(
    @StringRes val textRes: Int,
    /** False for the lines that report a success or a fact; they are not styled as errors. */
    val isError: Boolean = true,
) {
    WrongCredentials(R.string.account_error_credentials),

    /** An administrator closed the account. Said only after the right password or passkey, with the address to write to beside it. */
    AccountClosed(R.string.account_error_banned),
    PasskeyRefused(R.string.account_error_passkey),
    PasskeyNameInvalid(R.string.account_error_passkey_name),
    Throttled(R.string.account_error_throttled),
    Unknown(R.string.account_error_unknown),

    /** The site's `error.generic`: a setting that was not saved, with no words of its own for why. */
    Generic(R.string.error_generic),
    Unreachable(R.string.account_error_unreachable),
    SessionExpired(R.string.account_error_session_expired),

    NameRequired(R.string.account_error_name_required),
    NameLong(R.string.account_error_name_long),
    NameChars(R.string.account_error_name_chars),
    UsernameRequired(R.string.account_error_username_required),
    UsernameFormat(R.string.account_error_username_format),
    UsernameTaken(R.string.account_error_username_taken),
    EmailRequired(R.string.account_error_email_required),
    EmailFormat(R.string.account_error_email_format),
    EmailTaken(R.string.account_error_email_taken),
    PasswordRequired(R.string.account_error_password_required),
    PasswordShort(R.string.account_error_password_short),
    PasswordLong(R.string.account_error_password_long),
    PasswordWrong(R.string.account_error_password_wrong),

    /** An administrator has closed registration: nothing the person typed is wrong. */
    RegistrationClosed(R.string.account_error_registration_closed),
    Terms(R.string.account_error_terms),
    Altcha(R.string.account_error_altcha),
    OutOfRange(R.string.api_error_out_of_range),

    /** `api.error.required` and `api.error.invalid`: a value that is missing or has the wrong form. */
    Invalid(R.string.api_error_invalid),

    NoPasskeyOnDevice(R.string.account_passkey_none_on_device),
    PasskeyAlreadyOnDevice(R.string.account_passkey_already_on_device),
    PasskeysUnsupported(R.string.account_passkey_unsupported),
    PasskeyDeviceFailed(R.string.account_passkey_device_failed),

    PasskeyAdded(R.string.account_notice_passkey_added, isError = false),
    PasskeyRenamed(R.string.account_notice_passkey_renamed, isError = false),

    /** A device or browser was logged out from the list. It may hold a passkey, which a log out does not take. */
    DeviceSignedOut(R.string.account_notice_signed_out, isError = false),
    DeviceSignedOutPasskey(R.string.account_notice_signed_out_passkey, isError = false),
    OthersSignedOut(R.string.account_notice_signed_out_others, isError = false),
    OthersSignedOutPasskey(R.string.account_notice_signed_out_others_passkey, isError = false),
    ProfileSaved(R.string.account_notice_saved, isError = false),

    /** A setting of Sharing has saved itself. */
    SettingSaved(R.string.account_settings_saved, isError = false),
    AccountDeleted(R.string.account_notice_deleted, isError = false),

    /** The account was deleted on another device, and what this device held for it is removed (R24). */
    AccountDeletedElsewhere(R.string.map_trips_account_deleted, isError = false),
    DeviceErased(R.string.account_notice_device_erased, isError = false),

    /**
     * "Remove everything" did not finish (the database could not be read, so the pending discards could not be kept): ask again. Or a
     * deleted account's data had to stay because the storage is full.
     */
    DeviceEraseFailed(R.string.account_error_device_erase_failed),
    ;

    companion object {
        private val byServerKey =
            mapOf(
                "account.error.credentials" to WrongCredentials,
                "account.error.banned" to AccountClosed,
                "account.error.passkey" to PasskeyRefused,
                "account.error.passkey_name" to PasskeyNameInvalid,
                "account.error.throttled" to Throttled,
                "account.error.name_required" to NameRequired,
                "account.error.name_long" to NameLong,
                "account.error.name_chars" to NameChars,
                "account.error.username_required" to UsernameRequired,
                "account.error.username_format" to UsernameFormat,
                "account.error.username_taken" to UsernameTaken,
                "account.error.email_required" to EmailRequired,
                "account.error.email_format" to EmailFormat,
                "account.error.email_taken" to EmailTaken,
                "account.error.password_required" to PasswordRequired,
                "account.error.password_short" to PasswordShort,
                "account.error.password_long" to PasswordLong,
                "account.error.password_wrong" to PasswordWrong,
                "account.error.registration_closed" to RegistrationClosed,
                "account.error.terms" to Terms,
                "account.error.altcha" to Altcha,
                "api.error.out_of_range" to OutOfRange,
                "api.error.required" to Invalid,
                "api.error.invalid" to Invalid,
            )

        /** The line for a `422` text key; a key this version does not know gets the generic line. */
        fun forServerKey(key: String): AccountMessage = byServerKey[key] ?: Unknown

        /** The line for a call that did not succeed, or null for one that did. */
        fun of(result: ApiResult<*>): AccountMessage? =
            when (result) {
                is ApiResult.Ok -> null
                is ApiResult.Refused -> forServerKey(result.key)
                ApiResult.Throttled -> Throttled
                ApiResult.Unreachable -> Unreachable
                ApiResult.Unauthorized -> SessionExpired
                ApiResult.AccountDeleted -> AccountDeletedElsewhere
                ApiResult.NotFound, is ApiResult.Unexpected -> Unknown
            }

        /**
         * Why a setting was not saved, as the site says it under the row: the server's reason when the app has words for it, too many
         * tries, and otherwise (no network, no answer in time, anything else) that something went wrong.
         */
        fun ofSetting(result: ApiResult<*>): AccountMessage =
            when (result) {
                is ApiResult.Refused -> byServerKey[result.key] ?: Generic
                ApiResult.Throttled -> Throttled
                else -> Generic
            }

        /** The line for a ceremony the device did not finish; null when the user cancelled or it went well. */
        fun of(outcome: PasskeyOutcome): AccountMessage? =
            when (outcome) {
                is PasskeyOutcome.Answered, PasskeyOutcome.Cancelled -> null
                PasskeyOutcome.NoPasskey -> NoPasskeyOnDevice
                PasskeyOutcome.AlreadyRegistered -> PasskeyAlreadyOnDevice
                PasskeyOutcome.Unsupported -> PasskeysUnsupported
                PasskeyOutcome.Failed -> PasskeyDeviceFailed
            }
    }
}
