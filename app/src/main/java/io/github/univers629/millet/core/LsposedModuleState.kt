package io.github.univers629.millet.core

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * LSPosed 中某个已安装模块的**实际**启用状态与注入作用域。
 *
 * 只按「装了没有 / PackageManager 里启用了没有」判定冲突会产生误报：在模块管理器里停用模块
 * 并不会改变 APK 的 PackageManager 启用状态，停用后的墓碑 App 依旧处于 enabled。这里读取
 * LSPosed 自己的配置库，用「模块是否启用 + 是否注入 system_server」判断它是否真的还在抢冻结权。
 */
data class LsposedModuleState(
    val enabled: Boolean,
    val scope: Set<String>,
) {
    /** 是否真的注入了冻结链路宿主进程（system_server）。 */
    val hooksFrozenPipeline: Boolean
        get() = enabled && scope.any { it in FROZEN_PIPELINE_SCOPES }

    companion object {
        /** LSPosed 作用域里代表系统进程的写法。 */
        val FROZEN_PIPELINE_SCOPES: Set<String> = setOf("system", "android")
    }
}

/**
 * 读取 LSPosed 模块配置库，得到「哪个模块真的还启用着、注入了哪些进程」。
 *
 * 只读：需要 Root 权限把库文件连同 WAL 拷到应用私有缓存后再用 SQLite 打开，读完立即删除。
 * 没有 Root、库不存在或打开失败都返回 null，调用方据此退回「仅按安装状态判定」的旧逻辑。
 */
object LsposedModuleReader {

    private const val DB_PATH = "/data/adb/lspd/config/modules_config.db"
    private const val CACHE_DIR_NAME = "lspd_state"

    fun read(context: Context): Map<String, LsposedModuleState>? {
        if (!RootHelper.isRootGranted) return null
        val dir = File(context.cacheDir, CACHE_DIR_NAME)
        purge(dir)
        if (!dir.mkdirs() && !dir.isDirectory) return null
        val target = File(dir, "modules_config.db")
        if (!copyFromDevice(target)) {
            purge(dir)
            return null
        }
        return try {
            parse(target)?.also { states ->
                Logger.debug(
                    "LSPosed 模块状态: ${states.size} 个模块，其中启用 " +
                        "${states.count { it.value.enabled }} 个、注入 system_server " +
                        "${states.count { it.value.hooksFrozenPipeline }} 个"
                )
            }
        } catch (t: Throwable) {
            Logger.warn("LSPosed 模块状态读取失败: ${t::class.java.simpleName}: ${t.message}")
            null
        } finally {
            purge(dir)
        }
    }

    private fun copyFromDevice(target: File): Boolean {
        val walTarget = File("${target.absolutePath}-wal")
        val shmTarget = File("${target.absolutePath}-shm")
        // 由应用自身先建空文件，确保文件属主与 SELinux 标签归属当前应用，避免 cp 遗留 root/adb_data_file 标签
        try { target.createNewFile() } catch (_: Throwable) {}
        try { walTarget.createNewFile() } catch (_: Throwable) {}
        try { shmTarget.createNewFile() } catch (_: Throwable) {}
        val path = target.absolutePath
        val command = buildString {
            append("if [ -f \"").append(DB_PATH).append("\" ]; then ")
            append("cat \"").append(DB_PATH).append("\" > \"").append(path).append("\" 2>/dev/null; ")
            append("else rm -f \"").append(path).append("\"; fi; ")
            append("if [ -f \"").append(DB_PATH).append("-wal\" ]; then ")
            append("cat \"").append(DB_PATH).append("-wal\" > \"").append(path).append("-wal\" 2>/dev/null; ")
            append("else rm -f \"").append(path).append("-wal\"; fi; ")
            append("if [ -f \"").append(DB_PATH).append("-shm\" ]; then ")
            append("cat \"").append(DB_PATH).append("-shm\" > \"").append(path).append("-shm\" 2>/dev/null; ")
            append("else rm -f \"").append(path).append("-shm\"; fi")
        }
        // 与云端配置库一致：必须走全局挂载命名空间，否则读不到 /data/adb 下的数据
        RootHelper.execSu(command, mountMaster = true)
        return target.isFile && target.length() > 0L
    }

    private fun parse(target: File): Map<String, LsposedModuleState>? {
        // 对私有缓存副本优先以读写模式打开，使 SQLite 能映射 -shm 并重放 -wal 中的最新停用状态；
        // 原始 /data/adb/lspd/config/ 始终只读不改动，读取结束后立即删除临时副本。
        val db = runCatching {
            SQLiteDatabase.openDatabase(target.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        }.getOrElse {
            SQLiteDatabase.openDatabase(target.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        }
        return db.use { database ->
            val tables = readTableNames(database)
            when {
                "modules_state" in tables -> parseModernSchema(database, hasModulesTable = "modules" in tables, hasScopeTable = "scope" in tables)
                "modules" in tables -> parseLegacySchema(database, hasScopeTable = "scope" in tables)
                else -> null
            }
        }
    }

    private fun readTableNames(db: SQLiteDatabase): Set<String> {
        val names = HashSet<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }?.let(names::add)
            }
        }
        return names
    }

    private fun readColumnNames(db: SQLiteDatabase, table: String): Set<String> {
        val cols = HashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                val col = if (nameIdx >= 0) cursor.getString(nameIdx) else cursor.getString(1)
                col?.trim()?.takeIf { it.isNotEmpty() }?.let(cols::add)
            }
        }
        return cols
    }

    /** LSPosed 2.x（API 102）：`modules_state(module_pkg_name, enabled)` + `scope(module_pkg_name, app_pkg_name)`。 */
    private fun parseModernSchema(
        db: SQLiteDatabase,
        hasModulesTable: Boolean,
        hasScopeTable: Boolean,
    ): Map<String, LsposedModuleState> {
        val enabled = LinkedHashMap<String, Boolean>()
        if (hasModulesTable) {
            db.rawQuery("SELECT module_pkg_name FROM modules", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val pkg = cursor.getString(0)?.trim().orEmpty()
                    if (pkg.isNotEmpty()) enabled.putIfAbsent(pkg, false)
                }
            }
        }
        db.rawQuery("SELECT module_pkg_name, enabled FROM modules_state", null).use { cursor ->
            while (cursor.moveToNext()) {
                val pkg = cursor.getString(0)?.trim().orEmpty()
                if (pkg.isEmpty()) continue
                val on = cursor.getInt(1) != 0
                enabled[pkg] = (enabled[pkg] == true) || on
            }
        }
        val scopes = HashMap<String, MutableSet<String>>()
        if (hasScopeTable) {
            db.rawQuery("SELECT module_pkg_name, app_pkg_name FROM scope", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val pkg = cursor.getString(0)?.trim().orEmpty()
                    val app = cursor.getString(1)?.trim().orEmpty()
                    if (pkg.isEmpty() || app.isEmpty()) continue
                    scopes.getOrPut(pkg) { LinkedHashSet() }.add(app)
                }
            }
        }
        return assembleStates(enabled, scopes)
    }

    /** 旧版 LSPosed 1.9.x / JingMatrix：`modules(mid, module_pkg_name, enabled)` + `scope(mid, app_pkg_name)`。 */
    private fun parseLegacySchema(
        db: SQLiteDatabase,
        hasScopeTable: Boolean,
    ): Map<String, LsposedModuleState>? {
        val modCols = readColumnNames(db, "modules")
        if ("module_pkg_name" !in modCols || "enabled" !in modCols) return null
        val enabled = LinkedHashMap<String, Boolean>()
        db.rawQuery("SELECT module_pkg_name, enabled FROM modules", null).use { cursor ->
            while (cursor.moveToNext()) {
                val pkg = cursor.getString(0)?.trim().orEmpty()
                if (pkg.isEmpty()) continue
                val on = cursor.getInt(1) != 0
                enabled[pkg] = (enabled[pkg] == true) || on
            }
        }
        val scopes = HashMap<String, MutableSet<String>>()
        if (hasScopeTable) {
            val scopeCols = readColumnNames(db, "scope")
            val scopeSql = when {
                "mid" in modCols && "mid" in scopeCols && "app_pkg_name" in scopeCols ->
                    "SELECT m.module_pkg_name, s.app_pkg_name FROM scope s JOIN modules m ON s.mid = m.mid"
                "module_pkg_name" in scopeCols && "app_pkg_name" in scopeCols ->
                    "SELECT module_pkg_name, app_pkg_name FROM scope"
                else -> null
            }
            if (scopeSql != null) {
                db.rawQuery(scopeSql, null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val pkg = cursor.getString(0)?.trim().orEmpty()
                        val app = cursor.getString(1)?.trim().orEmpty()
                        if (pkg.isEmpty() || app.isEmpty()) continue
                        scopes.getOrPut(pkg) { LinkedHashSet() }.add(app)
                    }
                }
            }
        }
        return assembleStates(enabled, scopes)
    }

    private fun assembleStates(
        enabled: Map<String, Boolean>,
        scopes: Map<String, Set<String>>,
    ): Map<String, LsposedModuleState> {
        val result = LinkedHashMap<String, LsposedModuleState>()
        for ((pkg, on) in enabled) {
            result[pkg] = LsposedModuleState(enabled = on, scope = scopes[pkg].orEmpty())
        }
        for ((pkg, apps) in scopes) {
            if (pkg !in result) result[pkg] = LsposedModuleState(enabled = false, scope = apps)
        }
        return result
    }

    private fun purge(dir: File) {
        try {
            dir.deleteRecursively()
        } catch (_: Throwable) {
        }
    }
}
