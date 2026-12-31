package red.man10.man10market

import java.util.UUID

/**
 * プレイヤーに確かめてもらっている操作を覚えておき、確定のボタンが何度押されても、1回だけ実行されるようにする。
 *
 * 1人につき1つで、新しいものを出すと、前のボタンは無効になる。
 * 登録は通信用のスレッドから、ボタンはメインスレッドから呼ばれるので、どのスレッドから呼んでもよいようにしてある。
 *
 * @param lifetimeMs ボタンが有効な時間
 * @param now 今の時刻(ミリ秒)。進み続ける時計であること
 */
class ConfirmationBook<T>(private val lifetimeMs: Long, private val now: () -> Long) {

    sealed interface Result<out T> {

        /** 確定した。同じボタンで、これが2回返ることは無い */
        data class Confirmed<out T>(val value: T) : Result<T>

        /** 既に確定している */
        data class AlreadyConfirmed<out T>(val value: T) : Result<T>

        /** 期限が切れたか、やめたか、新しい確認に置き換わったか、確定したが実行されずに終わった */
        data object Invalid : Result<Nothing>
    }

    private class Entry<T>(val id: UUID, val value: T, val expiresAt: Long) {
        var confirmed = false
    }

    private val entries = HashMap<UUID, Entry<T>>()

    /** @param id ボタンに持たせる、この確認の ID */
    @Synchronized
    fun open(player: UUID, id: UUID, value: T) {

        val time = now()

        //押されずに残ったものを、ここで片付ける
        entries.values.removeIf { it.expiresAt <= time }

        entries[player] = Entry(id, value, time + lifetimeMs)
    }

    @Synchronized
    fun confirm(player: UUID, id: UUID): Result<T> {

        val entry = entries[player]?.takeIf { it.id == id } ?: return Result.Invalid

        //確定した後に期限が過ぎても、「期限切れ」ではなく「確定済み」と伝える
        if (entry.confirmed) return Result.AlreadyConfirmed(entry.value)
        if (entry.expiresAt <= now()) return Result.Invalid

        entry.confirmed = true
        return Result.Confirmed(entry.value)
    }

    /** @return やめたら true。確定した後や、無効になった後は何もせずに false */
    @Synchronized
    fun cancel(player: UUID, id: UUID): Boolean {

        val entry = entries[player] ?: return false
        if (entry.id != id || entry.confirmed || entry.expiresAt <= now()) return false

        entries.remove(player)
        return true
    }

    /** 確定した操作が、実行されずに終わった時に呼ぶ。この後にボタンを押しても、「確定済み」とは伝えない */
    @Synchronized
    fun discard(player: UUID, id: UUID) {
        if (entries[player]?.id == id) entries.remove(player)
    }
}
