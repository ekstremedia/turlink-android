package no.turlink.app.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which line the user reads for each answer of the server and of the device. */
class AccountMessageTest {
    /** Every key `docs/passkeys.md` and `docs/app-api.md` give the account routes, with the line each must have. */
    private val contractKeys =
        mapOf(
            "account.error.credentials" to AccountMessage.WrongCredentials,
            "account.error.banned" to AccountMessage.AccountClosed,
            "account.error.passkey" to AccountMessage.PasskeyRefused,
            "account.error.passkey_name" to AccountMessage.PasskeyNameInvalid,
            "account.error.throttled" to AccountMessage.Throttled,
            "account.error.name_required" to AccountMessage.NameRequired,
            "account.error.name_long" to AccountMessage.NameLong,
            "account.error.name_chars" to AccountMessage.NameChars,
            "account.error.username_required" to AccountMessage.UsernameRequired,
            "account.error.username_format" to AccountMessage.UsernameFormat,
            "account.error.username_taken" to AccountMessage.UsernameTaken,
            "account.error.email_required" to AccountMessage.EmailRequired,
            "account.error.email_format" to AccountMessage.EmailFormat,
            "account.error.email_taken" to AccountMessage.EmailTaken,
            "account.error.password_required" to AccountMessage.PasswordRequired,
            "account.error.password_short" to AccountMessage.PasswordShort,
            "account.error.password_long" to AccountMessage.PasswordLong,
            "account.error.password_wrong" to AccountMessage.PasswordWrong,
            "account.error.registration_closed" to AccountMessage.RegistrationClosed,
            "account.error.terms" to AccountMessage.Terms,
            "account.error.altcha" to AccountMessage.Altcha,
            "api.error.out_of_range" to AccountMessage.OutOfRange,
            "api.error.required" to AccountMessage.Invalid,
            "api.error.invalid" to AccountMessage.Invalid,
        )

    @Test
    fun `each text key of the contract has its own line, never the server's words`() {
        contractKeys.forEach { (key, line) -> assertEquals(key, line, AccountMessage.forServerKey(key)) }
        // Every key but the two the contract folds together has a line of its own.
        assertEquals(contractKeys.values.toSet().size, contractKeys.size - 1)
    }

    @Test
    fun `a key this version does not know falls back to the generic line`() {
        assertEquals(AccountMessage.Unknown, AccountMessage.forServerKey("account.error.added_next_year"))
        assertEquals(AccountMessage.Unknown, AccountMessage.forServerKey(""))
        // A sentence of the framework is never mistaken for a key.
        assertEquals(AccountMessage.Unknown, AccountMessage.forServerKey("The given data was invalid."))
    }

    @Test
    fun `every way a call can fail has a line, and success has none`() {
        assertNull(AccountMessage.of(ApiResult.Ok(Unit)))
        assertEquals(AccountMessage.WrongCredentials, AccountMessage.of(ApiResult.Refused("account.error.credentials")))
        assertEquals(AccountMessage.Throttled, AccountMessage.of(ApiResult.Throttled))
        assertEquals(AccountMessage.Unreachable, AccountMessage.of(ApiResult.Unreachable))
        assertEquals(AccountMessage.SessionExpired, AccountMessage.of(ApiResult.Unauthorized))
        assertEquals(AccountMessage.AccountDeletedElsewhere, AccountMessage.of(ApiResult.AccountDeleted))
        assertEquals(AccountMessage.Unknown, AccountMessage.of(ApiResult.NotFound))
        assertEquals(AccountMessage.Unknown, AccountMessage.of(ApiResult.Unexpected(500)))
    }

    @Test
    fun `a cancelled passkey sheet has no line`() {
        assertNull(AccountMessage.of(PasskeyOutcome.Cancelled))
        assertNull(AccountMessage.of(PasskeyOutcome.Answered("{}")))
        assertEquals(AccountMessage.NoPasskeyOnDevice, AccountMessage.of(PasskeyOutcome.NoPasskey))
        assertEquals(AccountMessage.PasskeyAlreadyOnDevice, AccountMessage.of(PasskeyOutcome.AlreadyRegistered))
        assertEquals(AccountMessage.PasskeysUnsupported, AccountMessage.of(PasskeyOutcome.Unsupported))
        assertEquals(AccountMessage.PasskeyDeviceFailed, AccountMessage.of(PasskeyOutcome.Failed))
    }

    @Test
    fun `only the lines that report a success or a fact are not styled as errors`() {
        assertEquals(
            setOf(
                AccountMessage.PasskeyAdded,
                AccountMessage.PasskeyRenamed,
                AccountMessage.DeviceSignedOut,
                AccountMessage.DeviceSignedOutPasskey,
                AccountMessage.OthersSignedOut,
                AccountMessage.OthersSignedOutPasskey,
                AccountMessage.ProfileSaved,
                AccountMessage.SettingSaved,
                AccountMessage.AccountDeleted,
                AccountMessage.AccountDeletedElsewhere,
                AccountMessage.DeviceErased,
            ),
            AccountMessage.entries.filterNot { it.isError }.toSet(),
        )
    }

    @Test
    fun `no two lines share a string`() {
        val strings = AccountMessage.entries.map { it.textRes }
        assertEquals(strings.size, strings.toSet().size)
    }
}
