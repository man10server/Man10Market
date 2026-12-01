package red.man10.man10market

import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import red.man10.man10market.Util.prefix
import java.util.*
import java.util.concurrent.ConcurrentHashMap

/**
 * 価格の変動などの、全体への通知。
 *
 * プレイヤーごとに、受け取らない設定にできる(/mce notify off)。
 * 設定はプレイヤーのデータに保存するので、ログインし直しても、サーバーを再起動しても残る。
 */
object MarketNotice : Listener {

    private lateinit var key: NamespacedKey

    //通知を受け取らないプレイヤー。通知はメインスレッドの外から出すので、プレイヤーのデータを直接読まずに、ここを見る
    private val muted: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    //onEnableでよぶ
    fun setup(plugin: JavaPlugin) {
        key = NamespacedKey(plugin, "notify_off")
        Bukkit.getPluginManager().registerEvents(this, plugin)

        //プラグインだけを読み込み直した場合は、ログイン済みのプレイヤーが居る
        Bukkit.getOnlinePlayers().forEach { load(it) }
    }

    fun isEnabled(p: Player): Boolean {
        return !muted.contains(p.uniqueId)
    }

    /** メインスレッドで呼ぶ */
    fun setEnabled(p: Player, enabled: Boolean) {

        if (enabled) {
            p.persistentDataContainer.remove(key)
            muted.remove(p.uniqueId)
            return
        }

        p.persistentDataContainer.set(key, PersistentDataType.BYTE, 1)
        muted.add(p.uniqueId)
    }

    /** 通知を受け取る設定のプレイヤー全員と、コンソールに送る */
    fun broadcast(message: String) {

        val text = Component.text(prefix + message)

        Bukkit.getConsoleSender().sendMessage(text)

        Bukkit.getOnlinePlayers().forEach {
            if (!muted.contains(it.uniqueId)) {
                it.sendMessage(text)
            }
        }
    }

    private fun load(p: Player) {
        if (p.persistentDataContainer.has(key, PersistentDataType.BYTE)) {
            muted.add(p.uniqueId)
        }
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        load(e.player)
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) {
        muted.remove(e.player.uniqueId)
    }
}
