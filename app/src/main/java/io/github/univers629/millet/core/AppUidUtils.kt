package io.github.univers629.millet.core

/**
 * Android 多用户与应用 UID 边界工具。
 *
 * HyperOS 双开空间固定使用 `userId = 999`，UID 形式为 `999 * 100000 + appId`（例如 `99910277`）。
 * 统一通过 [userIdOf] / [appIdOf] 处理，避免各模块把上界写死为 `19999` 而漏掉双开应用。
 */
object AppUidUtils {

    const val PER_USER_RANGE = 100_000
    const val MIN_APP_ID = 10_000
    const val MAX_APP_ID = 19_999
    const val PRIMARY_USER_ID = 0
    const val DUAL_APP_USER_ID = 999

    fun userIdOf(uid: Int): Int = if (uid >= 0) uid / PER_USER_RANGE else -1

    fun appIdOf(uid: Int): Int = if (uid >= 0) uid % PER_USER_RANGE else -1

    fun isDualAppUid(uid: Int): Boolean =
        userIdOf(uid) == DUAL_APP_USER_ID && appIdOf(uid) in MIN_APP_ID..MAX_APP_ID

    fun isManagedAppUid(uid: Int, includeDualApp: Boolean = true): Boolean {
        if (uid < MIN_APP_ID) return false
        val appId = appIdOf(uid)
        if (appId !in MIN_APP_ID..MAX_APP_ID) return false
        val userId = userIdOf(uid)
        return userId == PRIMARY_USER_ID || (includeDualApp && userId == DUAL_APP_USER_ID)
    }

    fun dualUidOf(primaryUid: Int): Int {
        if (primaryUid < MIN_APP_ID) return -1
        val appId = appIdOf(primaryUid)
        if (appId !in MIN_APP_ID..MAX_APP_ID) return -1
        return DUAL_APP_USER_ID * PER_USER_RANGE + appId
    }

    fun encodeQueryTarget(packageName: String, uid: Int): String =
        if (isDualAppUid(uid)) "$packageName#$DUAL_APP_USER_ID" else packageName

    private val POLICY_PACKAGE_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")

    fun validPolicyTarget(raw: String): Boolean {
        val (packageName, userId) = decodeQueryTarget(raw)
        return POLICY_PACKAGE_PATTERN.matches(packageName) &&
            (userId == PRIMARY_USER_ID || userId == DUAL_APP_USER_ID) &&
            raw == if (userId == DUAL_APP_USER_ID) "$packageName#$DUAL_APP_USER_ID" else packageName
    }

    fun containsPolicyTarget(targets: Set<String>, packageName: String, uid: Int): Boolean {
        if (!isManagedAppUid(uid) || !POLICY_PACKAGE_PATTERN.matches(packageName)) return false
        return encodeQueryTarget(packageName, uid) in targets
    }

    /**
     * 共享 UID 场景下检查该 UID 关联的任意包名是否命中目标策略集合。
     */
    fun containsAnyPolicyTarget(targets: Set<String>, packageNames: Collection<String>, uid: Int): Boolean {
        if (targets.isEmpty() || packageNames.isEmpty() || !isManagedAppUid(uid)) return false
        for (pkg in packageNames) {
            if (containsPolicyTarget(targets, pkg, uid)) return true
        }
        return false
    }

    fun policyPackagesForUser(targets: Set<String>, userId: Int): Set<String> {
        if (userId != PRIMARY_USER_ID && userId != DUAL_APP_USER_ID) return emptySet()
        val packages = LinkedHashSet<String>()
        for (target in targets) {
            if (!validPolicyTarget(target)) continue
            val (packageName, targetUserId) = decodeQueryTarget(target)
            if (targetUserId == userId) packages.add(packageName)
        }
        return packages
    }

    fun decodeQueryTarget(raw: String): Pair<String, Int> {
        val suffix = "#$DUAL_APP_USER_ID"
        return if (raw.endsWith(suffix) && raw.length > suffix.length) {
            raw.removeSuffix(suffix) to DUAL_APP_USER_ID
        } else {
            raw to PRIMARY_USER_ID
        }
    }
}
