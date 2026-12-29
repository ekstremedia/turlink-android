package no.turlink.app.account

/**
 * Account responses follow the server's `docs/passkeys.md` and `docs/app-api.md`. A common set of results
 * lets every screen handle rejections, expired sessions and network failures consistently.
 */
sealed interface ApiResult<out T> {
    /** `2xx` with the answer the route promises. */
    data class Ok<T>(
        val value: T,
    ) : ApiResult<T>

    /**
     * `422`: a refusal the user can act on. [key] is a text key such as `account.error.credentials`. [contactEmail] is the address to
     * write to, which only the refusal of a closed account carries, and only when the site has one (`docs/passkeys.md`, "A banned account").
     */
    data class Refused(
        val key: String,
        val contactEmail: String? = null,
    ) : ApiResult<Nothing>

    /** `401`: no token, or one that is revoked. The app signs out locally and keeps what the device holds. */
    data object Unauthorized : ApiResult<Nothing>

    /**
     * `401 api.error.account_deleted`: the account no longer exists. The app signs out and removes what
     * the device holds for it (`docs/app-api.md`, "Delete the account"; map-screen R24).
     */
    data object AccountDeleted : ApiResult<Nothing>

    /** `429`: too many attempts. */
    data object Throttled : ApiResult<Nothing>

    /** `404`: the thing is gone, or it is another account's. */
    data object NotFound : ApiResult<Nothing>

    /** No answer at all: no coverage, a timeout, a refused connection. */
    data object Unreachable : ApiResult<Nothing>

    /** Any other status, or an answer that is not what the contract says. */
    data class Unexpected(
        val status: Int,
    ) : ApiResult<Nothing>
}

/**
 * Account endpoints defined in the server's `docs/passkeys.md` and `docs/app-api.md`.
 *
 * An interface so that the screens' logic is tested against a fake of the contract: the real
 * passkey ceremony needs `https://turlink.no` and a listed signing certificate.
 */
interface AccountApi {
    /** `POST /api/auth/passkey/options`: opens a login ceremony. */
    suspend fun passkeyLoginOptions(): ApiResult<PasskeyCeremony>

    /** `POST /api/auth/passkey`: the device's answer to [ceremony], for a token. */
    suspend fun loginWithPasskey(
        ceremony: String,
        credentialJson: String,
        device: String,
    ): ApiResult<Session>

    /** `POST /api/auth/login`: the way in before the account has a passkey on this device. */
    suspend fun loginWithPassword(
        email: String,
        password: String,
        device: String,
    ): ApiResult<Session>

    /** `GET /api/auth/terms`: requirements for a new native signup. */
    suspend fun registrationTerms(): ApiResult<RegistrationTerms>

    /** `POST /api/auth/username`: check a generated candidate, or keep it locally when the check cannot finish. */
    suspend fun availableUsername(candidate: String): String?

    /** `POST /api/auth/register`: makes the account and logs it in. */
    suspend fun register(
        name: String,
        username: String,
        email: String,
        password: String,
        device: String,
        approval: RegistrationApproval,
    ): ApiResult<Session>

    /** `GET /api/me`. */
    suspend fun me(token: String): ApiResult<AccountProfile>

    /**
     * `PATCH /api/me`: changes the fields of [patch] and answers the whole account as `GET /api/me` does. A new email address needs
     * [currentPassword]; it is not part of the patch, so that no patch that is printed or kept holds it.
     */
    suspend fun updateProfile(
        token: String,
        patch: ProfilePatch,
        currentPassword: String? = null,
    ): ApiResult<AccountProfile>

    /** `DELETE /api/me` with the password: the account, its trips and its tokens are gone. */
    suspend fun deleteAccount(
        token: String,
        password: String,
    ): ApiResult<Unit>

    /** `DELETE /api/auth/token`: revokes the token in use. */
    suspend fun logout(token: String): ApiResult<Unit>

    /** `GET /api/passkeys`. */
    suspend fun passkeys(token: String): ApiResult<List<Passkey>>

    /**
     * `POST /api/passkeys/options`: opens a ceremony that adds a passkey to the account. Without [password] it is refused with
     * `account.error.password_required` when the login is more than ten minutes old (`docs/passkeys.md`).
     */
    suspend fun passkeyRegistrationOptions(
        token: String,
        password: String? = null,
    ): ApiResult<PasskeyCeremony>

    /** `POST /api/passkeys`: the device's new credential for [ceremony], stored under [name]. */
    suspend fun addPasskey(
        token: String,
        ceremony: String,
        credentialJson: String,
        name: String,
    ): ApiResult<Passkey>

    /** `PATCH /api/passkeys/{id}`: gives a passkey a new name. */
    suspend fun renamePasskey(
        token: String,
        id: Long,
        name: String,
    ): ApiResult<Passkey>

    /** `DELETE /api/passkeys/{id}`. */
    suspend fun removePasskey(
        token: String,
        id: Long,
    ): ApiResult<Unit>

    /** `GET /api/sign-ins`: the apps and browsers signed in to the account, this one first, then the one used last. */
    suspend fun signIns(token: String): ApiResult<List<SignIn>>

    /** `DELETE /api/sign-ins/{id}`: logs that one out. */
    suspend fun endSignIn(
        token: String,
        id: String,
    ): ApiResult<Unit>

    /** `DELETE /api/sign-ins`: logs every other one out; the one that asks stays. */
    suspend fun endOtherSignIns(token: String): ApiResult<Unit>

    /**
     * Whether the site has its page for a forgotten password now. It answers `404` while it cannot send mail, and there is no route of
     * `/api` that says so. False when it could not be asked.
     */
    suspend fun offersPasswordReset(): Boolean
}
