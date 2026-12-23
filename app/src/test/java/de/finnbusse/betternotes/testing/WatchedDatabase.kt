package de.finnbusse.betternotes.testing

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * An in-memory library database that counts what it is asked to do: every commit of the real one
 * is a sync of its log, every query work after each change of the table it reads.
 */
class WatchedDatabase {
    private val committed = AtomicInteger()
    private val asked = ConcurrentLinkedQueue<String>()

    /** Transactions that changed the library (not only Room's own notes, a table in memory) and were committed. */
    val commits: Int get() = committed.get()

    /** How often a query containing [sql] was run. */
    fun queries(sql: String): Int = asked.count { sql in it }

    fun forget() {
        committed.set(0)
        asked.clear()
    }

    fun container(): AppContainer {
        warmUpNativeGraphics()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .openHelperFactory { config -> watch(FrameworkSQLiteOpenHelperFactory().create(config)) }
            .build()
        return AppContainer(context, db)
    }

    private fun watch(helper: SupportSQLiteOpenHelper): SupportSQLiteOpenHelper = object : SupportSQLiteOpenHelper by helper {
        override val writableDatabase by lazy { watch(helper.writableDatabase) }
        override val readableDatabase get() = writableDatabase
    }

    private fun watch(db: SupportSQLiteDatabase): SupportSQLiteDatabase {
        val depth = ThreadLocal.withInitial { 0 }
        val successful = ThreadLocal<Boolean>()
        val writes = ThreadLocal<Boolean>()
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
            when (method.name) {
                "query" -> asked += (args[0] as? SupportSQLiteQuery)?.sql ?: args[0].toString()
                "setTransactionSuccessful" -> successful.set(true)
                "compileStatement" -> if (changesTheLibrary(args[0] as String)) writes.set(true)
                "endTransaction" -> {
                    depth.set(depth.get() - 1)
                    if (depth.get() == 0 && successful.get() == true && writes.get() == true) committed.incrementAndGet()
                }
            }
            if (method.name.startsWith("beginTransaction")) {
                if (depth.get() == 0) writes.set(false)
                successful.set(false)
                depth.set(depth.get() + 1)
            }
            try {
                method.invoke(db, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as SupportSQLiteDatabase
    }

    private fun changesTheLibrary(sql: String) =
        listOf("INSERT", "UPDATE", "DELETE", "REPLACE").any { sql.trimStart().startsWith(it, ignoreCase = true) } && "room_table_modification_log" !in sql
}
