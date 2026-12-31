package red.man10.man10market

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import red.man10.man10market.ConfirmationBook.Result.AlreadyConfirmed
import red.man10.man10market.ConfirmationBook.Result.Confirmed
import red.man10.man10market.ConfirmationBook.Result.Invalid
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Callable

class ConfirmationBookTest {

    private var time = 1_000L
    private val book = ConfirmationBook<String>(30_000) { time }

    private val steve = UUID.randomUUID()
    private val alex = UUID.randomUUID()
    private val id = UUID.randomUUID()

    @Test
    @DisplayName("確定: 最初の1回だけ確定し、2回目からは確定済みになる。期限が過ぎた後に押しても同じ")
    fun confirmsOnce() {

        book.open(steve, id, "order")

        assertEquals(Confirmed("order"), book.confirm(steve, id))
        assertEquals(AlreadyConfirmed("order"), book.confirm(steve, id))

        time += 60_000
        assertEquals(AlreadyConfirmed("order"), book.confirm(steve, id))
    }

    @Test
    @DisplayName("確定: 同時に何度押されても、確定するのは1回だけ")
    fun confirmsOnceConcurrently() {

        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)

        try {
            repeat(200) {
                val id = UUID.randomUUID()
                val start = CountDownLatch(1)
                book.open(steve, id, "order")

                val results = (1..threads).map { pool.submit(Callable { start.await(); book.confirm(steve, id) }) }
                start.countDown()

                assertEquals(1, results.map { it.get() }.count { it is Confirmed })
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    @DisplayName("確定: 期限が過ぎると無効になる")
    fun expires() {

        book.open(steve, id, "order")

        time += 29_999
        val later = UUID.randomUUID()
        book.open(alex, later, "other")
        assertEquals(Confirmed("order"), book.confirm(steve, id))

        time += 30_000
        assertEquals(Invalid, book.confirm(alex, later))
        assertEquals(false, book.cancel(alex, later))
    }

    @Test
    @DisplayName("確定: 新しい確認を出すと、前のボタンは無効になる")
    fun replaced() {

        val newer = UUID.randomUUID()
        book.open(steve, id, "old")
        book.open(steve, newer, "new")

        assertEquals(Invalid, book.confirm(steve, id))
        assertEquals(Confirmed("new"), book.confirm(steve, newer))
    }

    @Test
    @DisplayName("確定: 他のプレイヤーの確認は、確定もやめることもできない")
    fun otherPlayer() {

        book.open(steve, id, "order")

        assertEquals(Invalid, book.confirm(alex, id))
        assertEquals(false, book.cancel(alex, id))
        assertEquals(Confirmed("order"), book.confirm(steve, id))
    }

    @Test
    @DisplayName("取り下げ: 実行されずに終わった確認は、確定済みではなく無効になる。その間に出した新しい確認は残る")
    fun discard() {

        book.open(steve, id, "order")
        book.confirm(steve, id)
        book.discard(steve, id)
        assertEquals(Invalid, book.confirm(steve, id))

        val next = UUID.randomUUID()
        book.open(steve, next, "next")
        book.discard(steve, id)
        assertEquals(Confirmed("next"), book.confirm(steve, next))
    }

    @Test
    @DisplayName("やめる: やめた後は確定できない。確定した後は、やめられない")
    fun cancel() {

        book.open(steve, id, "order")
        assertEquals(true, book.cancel(steve, id))
        assertEquals(Invalid, book.confirm(steve, id))
        assertEquals(false, book.cancel(steve, id))

        val next = UUID.randomUUID()
        book.open(steve, next, "order")
        book.confirm(steve, next)
        assertEquals(false, book.cancel(steve, next))
        assertEquals(AlreadyConfirmed("order"), book.confirm(steve, next))
    }
}
