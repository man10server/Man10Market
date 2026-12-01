package red.man10.man10market

import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin
import red.man10.man10bank.BankAPI
import red.man10.man10bank.service.VaultManager
import red.man10.man10market.map.MappRenderer
import red.man10.man10market.util.Database
import red.man10.man10market.util.DbResult
import java.io.BufferedReader
import java.io.InputStreamReader
import java.sql.SQLException

class Man10Market : JavaPlugin() {

    companion object {
        lateinit var instance: Man10Market
        lateinit var bankAPI: BankAPI
        lateinit var vault: VaultManager

        //Man10ItemBankのMySQLManagerが廃止されたため、接続層はこちらで持つ
        lateinit var db: Database

        //既にCREATE済みのインデックスを作ろうとした時のエラー(CREATE INDEX IF NOT EXISTS が無いため必要)
        private const val ER_DUP_KEYNAME = 1061

        var isMarketOpen = false
        var csvPath = ""
    }


    //onEnableを最後まで通ったか。途中で失敗した場合にonDisableで未初期化のものへ触らないために持つ
    private var started = false

    override fun onEnable() {
        // Plugin startup logic
        saveDefaultConfig()

        instance = this
        bankAPI = BankAPI(this)
        vault = VaultManager(this)

        if (!vault.hook()) {
            throw Exception("Vaultが入っていません")
        }

        db = Database(this, "Man10Market")

        //DBに繋がらない・テーブルが用意できない状態で動かすと、
        //注文だけ受け付けて記録されない事態になるため起動を中止する
        if (!db.connect()) {
            logger.severe("MySQLへ接続できないため、Man10Marketを無効化します")
            Bukkit.getPluginManager().disablePlugin(this)
            return
        }

        if (!initializeTables()) {
            logger.severe("テーブルを初期化できないため、Man10Marketを無効化します")
            db.shutdown()
            Bukkit.getPluginManager().disablePlugin(this)
            return
        }

        getCommand("mce")!!.setExecutor(Command)

        MappRenderer.setup(this)
        MarketNotice.setup(this)
        loadMarketConfig()
        MarketData.init()

        started = true
    }

    override fun onDisable() {
        // Plugin shutdown logic
        if (!started) return

        //キューに残っている注文を捌き切ってからプールを閉じる。
        //先にプールを閉じると、実行中のジョブが書き込みに失敗する
        Market.stopTransactionQueue()
        db.shutdown()
    }

    fun loadMarketConfig() {
        reloadConfig()

        isMarketOpen = config.getBoolean("MarketOpen", false)
        csvPath = config.getString("CSVPath","")?:""
    }
    
    /**
     * table.sqlのテーブル・インデックスを作成する。
     *
     * CREATE INDEX は既存テーブルが大きいと通常のsocketTimeoutを超えるため、
     * プールではなく起動時専用のコネクションで実行する。
     */
    private fun initializeTables(): Boolean {

        logger.info("テーブルの初期化を開始します...")

        val statements = readTableSql() ?: return false

        val result = db.withStartupConnection("テーブル初期化") { con ->
            con.createStatement().use { st ->
                statements.forEach { sql ->
                    try {
                        st.execute(sql)
                    } catch (e: SQLException) {
                        //CREATE INDEX には IF NOT EXISTS が無いため、2回目以降の起動では必ず出る
                        if (e.errorCode != ER_DUP_KEYNAME) throw e
                    }
                }
            }
        }

        if (result is DbResult.Failure) {
            logger.severe("テーブルの初期化に失敗しました: ${result.message}")
            return false
        }

        logger.info("テーブルの初期化が完了しました")
        return true
    }

    /** jar内のtable.sqlをステートメント単位に分解する */
    private fun readTableSql(): List<String>? {

        val inputStream = getResource("table.sql")

        if (inputStream == null) {
            logger.severe("table.sqlファイルが見つかりません")
            return null
        }

        val statements = mutableListOf<String>()
        val sqlBuilder = StringBuilder()

        BufferedReader(InputStreamReader(inputStream)).use { reader ->

            var line: String?

            while (reader.readLine().also { line = it } != null) {

                // コメント行スキップ
                if (line!!.trim().startsWith("--")) {
                    continue
                }

                sqlBuilder.append(line).append("\n")

                // SQLステートメントの終わりを検出したら1件として確定
                if (line!!.trim().endsWith(";")) {
                    val sql = sqlBuilder.toString().trim()
                    if (sql.isNotEmpty()) {
                        statements.add(sql)
                    }
                    sqlBuilder.clear()
                }
            }
        }

        return statements
    }

}