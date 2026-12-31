package red.man10.man10market

import org.bukkit.plugin.java.JavaPlugin
import red.man10.man10market.map.MappRenderer
import red.man10.man10market.map.PriceMap

/**
 * 取引所のコマンドとメニュー。
 *
 * 板・約定・代金の出し入れは Man10MarketService が行う。
 * サービスとの通信は Man10ItemBank が持っているものを使うので、接続先の設定は Man10ItemBank の config.yml にある。
 */
class Man10Market : JavaPlugin() {

    companion object {
        lateinit var instance: Man10Market
    }

    override fun onEnable() {
        // Plugin startup logic

        //価格マップの登録情報を config.yml に持つ
        saveDefaultConfig()

        instance = this

        getCommand("mce")!!.setExecutor(Command)
        server.pluginManager.registerEvents(BankFailures, this)

        MappRenderer.setup(this)
        MarketNotice.setup(this)
        MarketConfirm.setup(config)
        PriceMap.loadFont(this)

        //銘柄の一覧はサービスから届く。届いた時点で、価格マップの登録と価格変動の通知が始まる
        MarketData.init()
    }

    override fun onDisable() {
        // Plugin shutdown logic
        // 送った注文の結果は、Man10ItemBank が停止する時に受け取り切る
    }

}
