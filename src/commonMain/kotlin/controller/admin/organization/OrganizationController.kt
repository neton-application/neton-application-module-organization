package controller.admin.organization

import kotlinx.serialization.Serializable
import logic.OrgAccountProvisionLogic
import logic.OrganizationLogic
import model.Organization
import neton.core.annotations.Body
import neton.core.annotations.Controller
import neton.core.annotations.Delete
import neton.core.annotations.Get
import neton.core.annotations.PathVariable
import neton.core.annotations.Permission
import neton.core.annotations.Post
import neton.core.annotations.Put
import neton.core.annotations.Query
import neton.core.http.BadRequestException

@Serializable
data class AdminUpdateOrgStatusReq(
    val id: Long,
    val status: Int,
)

/**
 * 后台创建组织（SPEC organization-integration §7.1）：组织与负责人账号一体初始化。
 * 负责人二选一：`ownerUsername`+`ownerPassword` 初始化新账号（账密由后台设定），
 * 或 `ownerAccountId` 选定已有账号。
 */
@Serializable
data class AdminCreateOrgReq(
    val name: String,
    val code: String = "",
    val logo: String = "",
    val remark: String = "",
    val ownerAccountId: Long? = null,
    val ownerUsername: String = "",
    val ownerPassword: String = "",
    val ownerNickname: String = "",
)

/**
 * 组织·后台管理（B 端管理台调用，走 system 管理员鉴权 + RBAC）。
 *
 * 路由前缀 /org，包 controller.admin.organization 表明后台侧别。权限串 organization:org:query /
 * :create / :update / :delete。组织创建收归后台（含负责人账号初始化，§7.1）；
 * 某组织内部的日常成员管理仍是 C 端主/子账号的事。
 */
@Controller("/org")
class OrganizationController(
    private val organizationLogic: OrganizationLogic,
    private val provision: OrgAccountProvisionLogic,
) {
    @Post("/create")
    @Permission("organization:org:create")
    suspend fun create(@Body body: AdminCreateOrgReq): Organization {
        val ownerId = when {
            body.ownerAccountId != null && body.ownerAccountId > 0 ->
                provision.requireAccount(body.ownerAccountId).id
            body.ownerUsername.isNotBlank() ->
                provision.provision(body.ownerUsername, body.ownerPassword, body.ownerNickname).id
            else -> throw BadRequestException("负责人账号二选一：ownerAccountId 或 ownerUsername+ownerPassword")
        }
        return organizationLogic.create(
            name = body.name,
            ownerAccountId = ownerId,
            logo = body.logo,
            code = body.code,
            remark = body.remark,
        )
    }

    @Get("/page")
    @Permission("organization:org:query")
    suspend fun page(
        @Query pageNo: Int = 1,
        @Query pageSize: Int = 20,
        @Query name: String? = null,
    ) = organizationLogic.page(pageNo, pageSize, name)

    @Get("/list")
    @Permission("organization:org:query")
    suspend fun list(): List<Organization> = organizationLogic.listAll()

    @Get("/get/{id}")
    @Permission("organization:org:query")
    suspend fun get(@PathVariable id: Long): Organization = organizationLogic.get(id)

    @Put("/update-status")
    @Permission("organization:org:update")
    suspend fun updateStatus(@Body body: AdminUpdateOrgStatusReq): Organization =
        organizationLogic.updateStatus(body.id, body.status)

    @Delete("/delete/{id}")
    @Permission("organization:org:delete")
    suspend fun delete(@PathVariable id: Long) = organizationLogic.delete(id)
}
