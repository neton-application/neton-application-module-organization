package controller.app.member

import enums.OrgMemberSource
import enums.OrgRole
import kotlinx.serialization.Serializable
import logic.OrgAccountProvisionLogic
import logic.OrganizationMemberLogic
import model.OrganizationMember
import neton.core.annotations.Body
import neton.core.annotations.Controller
import neton.core.annotations.Get
import neton.core.annotations.Post
import neton.core.annotations.Put
import neton.core.http.BadRequestException
import neton.core.interfaces.Identity
import port.OrganizationDirectory

@Serializable
data class AddMemberReq(
    val orgId: Long,
    val accountId: Long,
    val role: Int = OrgRole.MEMBER.code,
)

@Serializable
data class UpdateMemberRoleReq(
    val orgId: Long,
    val accountId: Long,
    val role: Int,
)

@Serializable
data class RemoveMemberReq(
    val orgId: Long,
    val accountId: Long,
)

/**
 * 负责人为本组织创建子账号（SPEC organization-integration §7.2）：新造 account + 纳入成员。
 * 账号由 organization 侧直接落库（同 §7.1 provisioning 机制），不经过 account 模块的注册流。
 * **username 不由调用方提供**——服务端按「组织标识 + 递增数字」自动生成（§7.2）。
 */
@Serializable
data class CreateMemberAccountReq(
    val orgId: Long,
    val password: String,
    val nickname: String = "",
    val role: Int = OrgRole.MEMBER.code,
)

@Serializable
data class MemberAccountCreated(
    val orgId: Long,
    val accountId: Long,
    val username: String,
    val nickname: String,
    val role: Int,
)

/**
 * 组织成员·用户面（主账号 / 管理员在自己的组织里增删改子账号）。
 *
 * 路由前缀 /app/org/member。两种加人方式：/create 新造 account 再纳入（负责人给组织开子账号，
 * SPEC §7.2）；/add 把一个已存在的 account 纳入并赋角色。账号本体规则由 module-account 定义，
 * organization 侧只做 provisioning。读=成员；增删改角色 / 建号=至少 ADMIN。
 */
@Controller("/org/member")
class OrganizationMemberSelfController(
    private val memberLogic: OrganizationMemberLogic,
    private val directory: OrganizationDirectory,
    private val provision: OrgAccountProvisionLogic,
    private val extensions: port.OrganizationExtensions? = null,
) {
    /**
     * 成员列表（含账号昵称/头像投影）。SPEC organization-integration §7.2：
     * ADMIN/OWNER 看全量；MEMBER 只看自己这一行（成员不得窥探同组织其他成员）。
     */
    @Get("/list")
    suspend fun list(identity: Identity, orgId: Long): List<OrganizationMemberLogic.OrgMemberView> {
        val me = identity.id.toLong()
        directory.requireRole(orgId, me, OrgRole.MEMBER)
        val all = memberLogic.listMembersWithProfile(orgId)
        return if (memberLogic.hasRole(orgId, me, OrgRole.ADMIN)) all else all.filter { it.accountId == me }
    }

    /**
     * 为本组织创建子账号并纳入成员（至少 ADMIN）。SPEC organization-integration §7.2：
     * 负责人只填昵称+密码，username 由服务端按组织标识自动生成；成员只能登录 console、
     * 看不到成员管理。不能授 OWNER。
     */
    @Post("/create")
    suspend fun createMemberAccount(identity: Identity, @Body req: CreateMemberAccountReq): MemberAccountCreated {
        directory.requireRole(req.orgId, identity.id.toLong(), OrgRole.ADMIN)
        if (req.role == OrgRole.OWNER.code) throw BadRequestException("OWNER 角色不能通过成员接口授予")
        val username = provision.nextMemberUsername(req.orgId)
        val account = provision.provision(username, req.password, req.nickname)
        val member = memberLogic.add(req.orgId, account.id, req.role, OrgMemberSource.ADMIN_INVITED.code)
        extensions?.memberChangedHooks()?.forEach { runCatching { it.afterMembersChanged(req.orgId, listOf(account.id)) } }
        return MemberAccountCreated(
            orgId = req.orgId,
            accountId = account.id,
            username = account.username ?: username,
            nickname = account.nickname,
            role = member.role,
        )
    }

    /** 添加 / 更新成员（至少 ADMIN；不能直接授 OWNER）。 */
    @Post("/add")
    suspend fun add(identity: Identity, @Body req: AddMemberReq): OrganizationMember {
        directory.requireRole(req.orgId, identity.id.toLong(), OrgRole.ADMIN)
        val member = memberLogic.add(req.orgId, req.accountId, req.role, OrgMemberSource.ADMIN_INVITED.code)
        extensions?.memberChangedHooks()?.forEach { runCatching { it.afterMembersChanged(req.orgId, listOf(req.accountId)) } }
        return member
    }

    /** 变更成员角色（至少 ADMIN）。 */
    @Put("/update-role")
    suspend fun updateRole(identity: Identity, @Body req: UpdateMemberRoleReq): OrganizationMember {
        directory.requireRole(req.orgId, identity.id.toLong(), OrgRole.ADMIN)
        val member = memberLogic.updateRole(req.orgId, req.accountId, req.role)
        extensions?.memberChangedHooks()?.forEach { runCatching { it.afterMembersChanged(req.orgId, listOf(req.accountId)) } }
        return member
    }

    /** 移除成员（至少 ADMIN，不能移除 OWNER）。 */
    @Post("/remove")
    suspend fun remove(identity: Identity, @Body req: RemoveMemberReq) {
        directory.requireRole(req.orgId, identity.id.toLong(), OrgRole.ADMIN)
        memberLogic.remove(req.orgId, req.accountId)
        extensions?.memberChangedHooks()?.forEach { runCatching { it.afterMembersChanged(req.orgId, listOf(req.accountId)) } }
    }
}
