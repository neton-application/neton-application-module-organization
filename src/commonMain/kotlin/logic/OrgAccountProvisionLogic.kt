package logic

import kotlin.time.Clock
import model.Account
import neton.core.annotations.Logic
import neton.core.http.BadRequestException
import neton.database.api.DbContext
import neton.database.dsl.*
import neton.logging.Logger
import neton.security.password.PasswordHasher
import port.AccountIdentityAdapter
import port.CreateMemberAccountCommand
import table.AccountTable

/**
 * 组织侧账号初始化（SPEC organization-integration §7.1 / §7.2）：后台建组织初始化负责人、
 * 负责人创建子账号都走这里。只写 account 表、**不签发会话**（刻意不走
 * AccountAuthLogic.register —— 它尾部必发 token，provisioning 不需要会话）。
 *
 * id 分配与写库都复用 module-account 的真源：`AccountIdentityAdapter.createOrBindAccount`
 * 从 account_users_id_seq 取号，`insertAccountWithProvidedId` 按该号原生写入
 * （框架默认 `AccountTable.insert` 会剥离 id 列，account_users.id 又无 DB 默认值，会 23502）。
 *
 * username 规则与 account 模块 AccountProfileLogic 同真源（其常量是 internal，跨模块不可见，
 * 这里镜像一份；改规则时两处同步）。
 */
@Logic(logger = "logic.org-account-provision")
class OrgAccountProvisionLogic(
    private val log: Logger,
    private val db: DbContext,
    private val identityAdapter: AccountIdentityAdapter,
) {
    private val usernameRegex = Regex("^[a-z][a-z0-9_]{2,31}$")
    private val usernameReserved = setOf(
        "admin", "administrator", "system", "assistant", "support", "help",
        "root", "owner", "moderator", "mod", "bot",
        "null", "undefined", "none", "test", "user",
        "anonymous", "guest", "official", "staff",
        "privchat", "service",
    )

    /** 建新账号（明文密码在此哈希落库）；username 归一小写，冲突即报错。 */
    suspend fun provision(username: String, password: String, nickname: String): Account {
        val name = username.trim().lowercase()
        if (!usernameRegex.matches(name)) {
            throw BadRequestException("账号格式：3-32 位，小写字母开头，仅小写字母/数字/下划线")
        }
        if (name in usernameReserved) throw BadRequestException("保留账号：$name")
        if (password.length < 8) throw BadRequestException("密码至少 8 位")
        if (AccountTable.oneWhere { Account::username eq name } != null) {
            throw BadRequestException("账号已存在：$name")
        }
        // 主键由 account 模块的身份适配器从 account_users_id_seq 取号——与
        // AccountAuthLogic.register 同一条路径；再走 insertAccountWithProvidedId 原生写入，
        // 因为 AccountTable.insert 默认剥离 id 列，而 account_users.id 无 DB 默认值（会 23502）。
        val ref = identityAdapter.createOrBindAccount(CreateMemberAccountCommand(username = name))
        val account = insertAccountWithProvidedId(
            db,
            Account(
                id = ref.memberId,
                identityProvider = ref.provider,
                username = name,
                usernameUpdatedAt = Clock.System.now().toEpochMilliseconds(),
                password = PasswordHasher.hash(password),
                nickname = nickname.trim().ifEmpty { name },
            )
        )
        log.info("org.account.provisioned", mapOf("accountId" to account.id, "username" to name))
        return account
    }

    /** 选定已有账号作为负责人/成员；不存在即报错（防幽灵引用）。 */
    suspend fun requireAccount(accountId: Long): Account =
        AccountTable.get(accountId) ?: throw BadRequestException("账号不存在：$accountId")
}
