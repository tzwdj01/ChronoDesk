package com.chronodesk.app.data

import com.chronodesk.app.data.model.LongbridgeCapsulePnlMode
import com.chronodesk.app.data.model.LongbridgeCashItem
import com.chronodesk.app.data.model.LongbridgeFullSnapshot
import com.chronodesk.app.data.model.LongbridgeProfitPeriod
import com.chronodesk.app.data.model.LongbridgeRatePair
import com.chronodesk.app.data.model.LongbridgeSettings
import java.time.LocalDate
import com.chronodesk.app.data.provider.LongbridgeAuthResult
import com.chronodesk.app.data.provider.LongbridgeDataProvider
import com.chronodesk.app.data.provider.LongbridgeFetchResult
import com.chronodesk.app.data.security.TokenRedactor
import com.chronodesk.app.ui.longbridge.resolveLongbridgePnlColor
import com.chronodesk.app.ui.theme.InkStatusGreen
import com.chronodesk.app.ui.theme.InkWarningRed
import com.chronodesk.app.ui.theme.TechEmerald
import com.chronodesk.app.ui.theme.TechRose
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class LongbridgeProviderAndPortfolioTest {

    private lateinit var server: MockWebServer
    private lateinit var provider: LongbridgeDataProvider

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        provider = LongbridgeDataProvider(
            httpClient = OkHttpClient.Builder().build(),
            mcpBaseUrlOverride = baseUrl,
            oauthBaseUrlOverride = "$baseUrl/oauth2"
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `authenticate tool parses SSE response and extracts Bearer token`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    "event: message\n" +
                        "data: " + JSONObject().apply {
                            put("jsonrpc", "2.0")
                            put("id", 1)
                            put("result", JSONObject().apply {
                                put("isError", false)
                                put("content", JSONArray().apply {
                                    put(JSONObject().apply {
                                        put("type", "text")
                                        put(
                                            "text",
                                            "Authentication succeeded! Add header `Authorization: Bearer lb_mcp_secret_token_987654` to connect."
                                        )
                                    })
                                })
                            })
                        }.toString() + "\n\n"
                )
        )

        val result = provider.exchangeOneTimeAuthCode("CN", "valid_code_123")
        assertTrue(result is LongbridgeAuthResult.Success)
        val success = result as LongbridgeAuthResult.Success
        assertEquals("lb_mcp_secret_token_987654", success.accessToken)

        val req = server.takeRequest()
        assertEquals("/agent", req.path)
        val reqJson = JSONObject(req.body.readUtf8())
        assertEquals("tools/call", reqJson.getString("method"))
        val params = reqJson.getJSONObject("params")
        assertEquals("authenticate", params.getString("name"))
        assertEquals("valid_code_123", params.getJSONObject("arguments").getString("auth_code"))
    }

    @Test
    fun `fetchSnapshot aggregates MCP tools, currency rates, and intraday trade-adjusted PnL`() = runTest {
        installStandardMcpDispatcher(
            executionsResponseProvider = {
                okJsonEnvelope(
                    JSONObject().put(
                        "trades",
                        JSONArray().apply {
                            put(JSONObject().apply {
                                put("symbol", "0700.HK")
                                put("side", "Buy")
                                put("quantity", "50")
                                put("price", "405.00")
                            })
                            put(JSONObject().apply {
                                put("symbol", "0700.HK")
                                put("side", "Sell")
                                put("quantity", "20")
                                put("price", "415.00")
                            })
                        }
                    ).toString()
                )
            },
            includeUsPostMarket = false
        )

        val res = provider.fetchSnapshot(
            accessToken = "tok_test_abc",
            settings = LongbridgeSettings(
                enabled = true,
                displayCurrency = "HKD",
                includeExtendedHours = true
            )
        )

        assertTrue("Expected Success but got $res", res is LongbridgeFetchResult.Success)
        val snap = (res as LongbridgeFetchResult.Success).snapshot

        assertEquals("ACC-8801", snap.accountId)
        assertEquals("港美主账户", snap.accountName)
        assertEquals("HKD", snap.baseCurrency)
        assertEquals(200_000.0, snap.netAssets ?: 0.0, 0.01)
        assertEquals(45_000.0, snap.totalCash ?: 0.0, 0.01)
        assertEquals(120_000.0, snap.buyPower ?: 0.0, 0.01)
        assertEquals(32_500.0, snap.cumulativePl ?: 0.0, 0.01)

        // 0700.HK: qty=130, init=100, prevClose=400, lastDone=412, buy=50@405, sell=20@415
        // todayPl = 130*412 - 100*400 + 8300 - 20250 = 53560 - 40000 + 8300 - 20250 = 1610.0 HKD
        val tencent = snap.positions.first { it.symbol == "0700.HK" }
        assertEquals(1610.0, tencent.todayPl ?: 0.0, 0.01)
        // MarketValue = 130 * 412 = 53560.0
        assertEquals(53_560.0, tencent.marketValue ?: 0.0, 0.01)

        // AAPL.US: qty=10, init=10, prevClose=220, lastDone=225 -> +50 USD = +389 HKD (@7.78)
        val aapl = snap.positions.first { it.symbol == "AAPL.US" }
        assertEquals(50.0, aapl.todayPl ?: 0.0, 0.01)

        // Total Today P&L in HKD = 1610 + 50 * 7.78 = 1999.0
        assertEquals(1_999.0, snap.todayPl ?: 0.0, 0.05)
        // Prev Equity = 200000 - 1999 = 198001 -> rate ~= 1.00959%
        assertEquals((1_999.0 / 198_001.0) * 100.0, snap.todayPlRatePercent ?: 0.0, 0.02)
    }

    @Test
    fun `US extended hours quote is selected only when includeExtendedHours is true`() = runTest {
        installStandardMcpDispatcher(
            executionsResponseProvider = { okJsonEnvelope("{\"trades\":[]}") },
            includeUsPostMarket = true
        )

        val withExt = provider.fetchSnapshot(
            accessToken = "tok_test_abc",
            settings = LongbridgeSettings(enabled = true, includeExtendedHours = true)
        ) as LongbridgeFetchResult.Success
        val aaplExt = withExt.snapshot.positions.first { it.symbol == "AAPL.US" }
        assertEquals(231.0, aaplExt.lastDone ?: 0.0, 0.01)
        assertEquals("盘后", aaplExt.sessionTag)
        assertEquals(110.0, aaplExt.todayPl ?: 0.0, 0.01) // (231 - 220) * 10

        val regOnly = provider.fetchSnapshot(
            accessToken = "tok_test_abc",
            settings = LongbridgeSettings(enabled = true, includeExtendedHours = false)
        ) as LongbridgeFetchResult.Success
        val aaplReg = regOnly.snapshot.positions.first { it.symbol == "AAPL.US" }
        assertEquals(225.0, aaplReg.lastDone ?: 0.0, 0.01)
        assertNull(aaplReg.sessionTag)
        assertEquals(50.0, aaplReg.todayPl ?: 0.0, 0.01) // (225 - 220) * 10
    }

    @Test
    fun `missing scope 403308 on today_executions degrades gracefully without failing snapshot`() = runTest {
        installStandardMcpDispatcher(
            executionsResponseProvider = {
                errorJsonEnvelope("{\"code\":403308,\"message\":\"missing trade.read scope\"}")
            },
            includeUsPostMarket = false
        )

        val res = provider.fetchSnapshot(
            accessToken = "tok_test_abc",
            settings = LongbridgeSettings(enabled = true, includeExtendedHours = false)
        )
        assertTrue("Expected graceful Success on 403308, got $res", res is LongbridgeFetchResult.Success)
        val snap = (res as LongbridgeFetchResult.Success).snapshot
        // Falls back to simple quantity * (lastDone - prevClose) = 130 * (412 - 400) = 1560.0
        val tencent = snap.positions.first { it.symbol == "0700.HK" }
        assertEquals(1_560.0, tencent.todayPl ?: 0.0, 0.01)
    }

    @Test
    fun `HTTP 401 returns AuthExpired and OAuth refresh token flow succeeds`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":\"invalid_token\"}"))
        val fetchRes = provider.fetchSnapshot("expired_token", LongbridgeSettings(enabled = true))
        assertTrue(fetchRes is LongbridgeFetchResult.AuthExpired)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    JSONObject().apply {
                        put("access_token", "new_access_tok_555")
                        put("refresh_token", "new_refresh_tok_666")
                        put("expires_in", 3600)
                    }.toString()
                )
        )
        val refreshRes = provider.refreshAccessToken("CN", "client_abc", "old_refresh_tok")
        assertTrue(refreshRes is LongbridgeAuthResult.Success)
        val refreshed = refreshRes as LongbridgeAuthResult.Success
        assertEquals("new_access_tok_555", refreshed.accessToken)
        assertEquals("new_refresh_tok_666", refreshed.refreshToken)
    }

    @Test
    fun `PKCE S256 generation, callback state check, credential JSON parser, and secret redaction`() {
        val pkce = provider.generatePkcePair()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(pkce.codeVerifier.toByteArray(Charsets.US_ASCII))
        val expectedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        assertEquals(expectedChallenge, pkce.codeChallenge)

        val validCb = provider.extractCodeFromCallbackInput(
            "http://127.0.0.1:41234/callback?code=auth_code_99&state=${pkce.state}",
            expectedState = pkce.state
        )
        assertEquals("auth_code_99", validCb.getOrNull())

        val mismatchCb = provider.extractCodeFromCallbackInput(
            "http://127.0.0.1:41234/callback?code=auth_code_99&state=evil_state",
            expectedState = pkce.state
        )
        assertTrue(mismatchCb.isFailure)

        val cred = LongbridgeDataProvider.parseCredentialInput(
            """{"access_token":"tok_a","refresh_token":"tok_r","client_id":"cid_1","expires_in":7200}"""
        )
        assertNotNull(cred)
        assertEquals("tok_a", cred!!.accessToken)
        assertEquals("tok_r", cred.refreshToken)
        assertEquals("cid_1", cred.clientId)

        val camelCred = LongbridgeDataProvider.parseCredentialInput(
            """{"accessToken":"tok_camel","refreshToken":"rt_camel","clientId":"cid_camel"}"""
        )
        assertEquals("tok_camel", camelCred?.accessToken)
        assertEquals("rt_camel", camelCred?.refreshToken)
        assertEquals("cid_camel", camelCred?.clientId)

        val directDataCred = LongbridgeDataProvider.parseCredentialInput("""{"data":"tok_direct_string_987"}""")
        assertEquals("tok_direct_string_987", directDataCred?.accessToken)

        assertNull(LongbridgeDataProvider.extractTokenFromAuthenticateText("""{"error":"invalid_params"}"""))
        assertNull(LongbridgeDataProvider.extractTokenFromAuthenticateText("""[{"msg":"bad"}]"""))

        val rawLog = """{"auth_code":"secret_1234","registration_access_token":"reg_tok_abcd"}"""
        val redacted = TokenRedactor.redactJsonString(rawLog)
        assertFalse(redacted.contains("secret_1234"))
        assertFalse(redacted.contains("reg_tok_abcd"))
    }

    @Test
    fun `reprojectToCurrency, privacy masking, capsule formatters, and Red-Up Green-Down color scheme switch`() {
        val rates = listOf(
            LongbridgeRatePair("HKD", "USD", 7.80),
            LongbridgeRatePair("HKD", "CNY", 1.08)
        )
        val snapHkd = LongbridgeFullSnapshot(
            baseCurrency = "HKD",
            displayCurrency = "HKD",
            netAssets = 78_000.0,
            totalCash = 15_600.0,
            todayPl = 780.0,
            todayPlRatePercent = 1.01,
            rawNetAssetsInBase = 78_000.0,
            rawTotalCashInBase = 15_600.0,
            rawTodayPlInBase = 780.0,
            exchangeRates = rates,
            cashDetails = listOf(LongbridgeCashItem("HKD", availableCash = 15_600.0))
        )

        val usdView = snapHkd.reprojectToCurrency("USD")
        assertEquals("USD", usdView.displayCurrency)
        assertEquals(10_000.0, usdView.netAssets ?: 0.0, 0.01)
        assertEquals(2_000.0, usdView.totalCash ?: 0.0, 0.01)
        assertEquals(100.0, usdView.todayPl ?: 0.0, 0.01)

        // Masking hides monetary amounts while preserving rate percent
        assertEquals("HK$ ****", snapHkd.formattedNetAssets(masked = true))
        assertEquals("HK$ ****", snapHkd.formattedTodayPl(masked = true))
        assertEquals("+1.01%", snapHkd.formattedTodayPlRate())
        assertEquals("HK$78,000.00", snapHkd.formattedNetAssets(masked = false))

        // Capsule Today P&L formatting (normal, compact >= 100 & >= 100_000 & < 100, masked)
        assertEquals("+HK$780.00", snapHkd.formattedCapsuleTodayPl(masked = false, compact = false))
        assertEquals("+HK$780", snapHkd.formattedCapsuleTodayPl(masked = false, compact = true))
        assertEquals("+HK$12.35", snapHkd.copy(todayPl = 12.35).formattedCapsuleTodayPl(masked = false, compact = true))
        assertEquals("HK$****", snapHkd.formattedCapsuleTodayPl(masked = true, compact = true))
        val largeSnap = snapHkd.copy(todayPl = -123_456.0)
        assertEquals("-HK$12.3万", largeSnap.formattedCapsuleTodayPl(masked = false, compact = false))
        assertEquals("-HK$12.3万", largeSnap.formattedCapsuleTodayPl(masked = false, compact = true))

        // Compact secondary metric formatters
        assertEquals("HK$37.8万", LongbridgeFullSnapshot.formatUnsignedCompactMetric(378_178.96, "HKD"))
        assertEquals("+HK$4.3万", LongbridgeFullSnapshot.formatSignedCompactMoney(42_680.50, "HKD"))

        // Color scheme switching: Red-Up/Green-Down vs Green-Up/Red-Down
        assertEquals(InkWarningRed, resolveLongbridgePnlColor(100.0, isRedUpGreenDown = true, isNightMode = false))
        assertEquals(InkStatusGreen, resolveLongbridgePnlColor(-100.0, isRedUpGreenDown = true, isNightMode = false))
        assertEquals(InkStatusGreen, resolveLongbridgePnlColor(100.0, isRedUpGreenDown = false, isNightMode = false))
        assertEquals(InkWarningRed, resolveLongbridgePnlColor(-100.0, isRedUpGreenDown = false, isNightMode = false))
        assertEquals(TechRose, resolveLongbridgePnlColor(50.0, isRedUpGreenDown = true, isNightMode = true))
        assertEquals(TechEmerald, resolveLongbridgePnlColor(50.0, isRedUpGreenDown = false, isNightMode = true))
    }

    @Test
    fun `fetchSnapshot parses US HK CN benchmark indices and market temperatures with graceful partial fallback`() = runTest {
        installStandardMcpDispatcher(
            executionsResponseProvider = { okJsonEnvelope("{\"trades\":[]}") },
            includeUsPostMarket = false,
            marketTemperatureProvider = { mkt ->
                when (mkt) {
                    "US" -> okJsonEnvelope("""{"data":{"temperature":70,"description":"Warm","valuation":59,"sentiment":82,"updated_at":"1732435200"}}""")
                    "HK" -> okJsonEnvelope("""{"temperature":46,"description":"Moderate","valuation":38,"sentiment":52}""")
                    else -> errorJsonEnvelope("""{"code":403308,"message":"missing quote scope"}""")
                }
            }
        )

        val res = provider.fetchSnapshot("tok_test_abc", LongbridgeSettings(enabled = true))
        assertTrue("Expected Success even when CN market_temperature fails: $res", res is LongbridgeFetchResult.Success)
        val snap = (res as LongbridgeFetchResult.Success).snapshot

        assertEquals(7, snap.safeMarketIndices.size)
        val nasdaq = snap.safeMarketIndices.first { it.symbol == ".IXIC.US" }
        assertEquals("纳指", nasdaq.shortName)
        assertEquals("US", nasdaq.market)
        assertEquals(1.0, nasdaq.changeRatePercent ?: 0.0, 0.01)

        val hsi = snap.safeMarketIndices.first { it.symbol == "HSI.HK" }
        assertEquals(-0.50, hsi.changeRatePercent ?: 0.0, 0.01)

        assertEquals(2, snap.safeMarketTemperatures.size)
        val usTemp = snap.safeMarketTemperatures.first { it.market == "US" }
        assertEquals(70, usTemp.temperature)
        assertEquals("偏热", usTemp.statusLabel)
        assertEquals(59, usTemp.valuation)
        assertEquals(82, usTemp.sentiment)
    }

    @Test
    fun `LongbridgeProfitPeriod resolves 6 time windows, cycle order, and defaults to ALL`() {
        assertEquals(LongbridgeProfitPeriod.ALL, LongbridgeProfitPeriod.fromKey(null))
        assertEquals(LongbridgeProfitPeriod.ALL, LongbridgeProfitPeriod.fromKey("UNKNOWN"))
        assertEquals(LongbridgeProfitPeriod.ALL, LongbridgeSettings().resolvedProfitPeriod)
        assertEquals(LongbridgeCapsulePnlMode.TODAY, LongbridgeSettings().resolvedCapsulePnlMode)
        assertEquals("当日", LongbridgeSettings().capsulePeriodShortLabel)
        assertEquals(
            "全部",
            LongbridgeSettings(capsulePnlMode = LongbridgeCapsulePnlMode.CUMULATIVE.key).capsulePeriodShortLabel
        )

        val refDate = LocalDate.of(2026, 12, 1)
        assertEquals("2026-12-01" to "2026-12-01", LongbridgeProfitPeriod.THIS_MONTH.resolveDateRange(refDate))
        assertEquals("2026-11-01" to "2026-12-01", LongbridgeProfitPeriod.LAST_1M.resolveDateRange(refDate))
        assertEquals("2026-06-01" to "2026-12-01", LongbridgeProfitPeriod.LAST_6M.resolveDateRange(refDate))
        assertEquals("2026-01-01" to "2026-12-01", LongbridgeProfitPeriod.THIS_YEAR.resolveDateRange(refDate))
        assertEquals("2025-12-01" to "2026-12-01", LongbridgeProfitPeriod.LAST_1Y.resolveDateRange(refDate))
        assertNull(LongbridgeProfitPeriod.ALL.resolveDateRange(refDate))
        assertEquals("2018-01-01" to "2026-12-01", LongbridgeProfitPeriod.ALL.resolveAllTimeFallbackRange(refDate))

        // 完整 6 周期循环
        var cursor = LongbridgeProfitPeriod.THIS_MONTH
        val visited = mutableListOf<LongbridgeProfitPeriod>()
        repeat(6) {
            visited.add(cursor)
            cursor = cursor.next()
        }
        assertEquals(LongbridgeProfitPeriod.entries, visited)
        assertEquals(LongbridgeProfitPeriod.THIS_MONTH, cursor)
    }

    @Test
    fun `parseProfitAnalysis extracts cumulative amount and percentage rate across formats`() {
        // 1. 标准小数比率（0.6128 -> 61.28%）
        val decimalRate = provider.parseProfitAnalysis(
            """{"summary":{"sum_profit":"64280.50","sum_profit_rate":"0.6128","currency":"HKD"}}"""
        )
        assertEquals(64280.50, decimalRate.amount ?: 0.0, 0.01)
        assertEquals(61.28, decimalRate.ratePercent ?: 0.0, 0.01)
        assertEquals("HKD", decimalRate.currency)

        // 2. 带 % 后缀字符串（"-8.45%" -> -8.45）
        val percentString = provider.parseProfitAnalysis(
            """{"data":{"total_profit":"-1234.50","total_simple_earning_yield":"-8.45%","currency":"USD"}}"""
        )
        assertEquals(-1234.50, percentString.amount ?: 0.0, 0.01)
        assertEquals(-8.45, percentString.ratePercent ?: 0.0, 0.01)
        assertEquals("USD", percentString.currency)

        // 3. 接口未直接返回比率但提供投入成本时反推收益率
        val fallbackComputed = provider.parseProfitAnalysis(
            """{"summary":{"sum_profit":"25000.00","invest_amount":"100000.00","currency":"HKD"}}"""
        )
        assertEquals(25000.00, fallbackComputed.amount ?: 0.0, 0.01)
        assertEquals(25.0, fallbackComputed.ratePercent ?: 0.0, 0.01)

        // 4. 比率字段为百分数而非小数时，借助 invest_amount 交叉校验避免误乘 100
        val crossChecked = provider.parseProfitAnalysis(
            """{"summary":{"sum_profit":"12000.00","invest_amount":"100000.00","profit_rate":"12.00","currency":"HKD"}}"""
        )
        assertEquals(12.0, crossChecked.ratePercent ?: 0.0, 0.01)
    }

    @Test
    fun `resolveCapsulePnl switches between TODAY and CUMULATIVE with distinct tags and preserves rate on reproject`() {
        val snapshot = LongbridgeFullSnapshot(
            baseCurrency = "HKD",
            displayCurrency = "HKD",
            netAssets = 389_000.0,
            todayPl = 3_420.50,
            todayPlRatePercent = 0.89,
            cumulativePl = 64_280.50,
            cumulativePlRatePercent = 19.79,
            cumulativePeriod = LongbridgeProfitPeriod.LAST_6M.key,
            rawNetAssetsInBase = 389_000.0,
            rawTodayPlInBase = 3_420.50,
            rawCumulativePlInBase = 64_280.50,
            rawCumulativeCurrency = "HKD",
            exchangeRates = listOf(LongbridgeRatePair("HKD", "USD", 7.80))
        )

        val todayDisplay = snapshot.resolveCapsulePnl(
            LongbridgeSettings(capsulePnlMode = LongbridgeCapsulePnlMode.TODAY.key)
        )
        assertEquals("当日", todayDisplay.periodLabel)
        assertEquals("+HK$3,420", todayDisplay.formattedAmount)
        assertEquals("+0.89%", todayDisplay.formattedRate)

        val smallToday = snapshot.copy(todayPl = 912.13).resolveCapsulePnl(
            LongbridgeSettings(capsulePnlMode = LongbridgeCapsulePnlMode.TODAY.key)
        )
        assertEquals("+HK$912.13", smallToday.formattedAmount)

        val cumDisplay = snapshot.resolveCapsulePnl(
            LongbridgeSettings(
                profitPeriod = LongbridgeProfitPeriod.LAST_6M.key,
                capsulePnlMode = LongbridgeCapsulePnlMode.CUMULATIVE.key
            ),
            compact = false
        )
        assertEquals("近6月", cumDisplay.periodLabel)
        assertEquals("+HK$64,280", cumDisplay.formattedAmount)
        assertEquals("+19.79%", cumDisplay.formattedRate)

        val cumCompactDisplay = snapshot.resolveCapsulePnl(
            LongbridgeSettings(
                profitPeriod = LongbridgeProfitPeriod.LAST_6M.key,
                capsulePnlMode = LongbridgeCapsulePnlMode.CUMULATIVE.key
            ),
            compact = true
        )
        assertEquals("+HK$6.4万", cumCompactDisplay.formattedAmount)

        val maskedDisplay = snapshot.resolveCapsulePnl(
            LongbridgeSettings(
                profitPeriod = LongbridgeProfitPeriod.ALL.key,
                capsulePnlMode = LongbridgeCapsulePnlMode.CUMULATIVE.key,
                privacyMaskAmounts = true
            )
        )
        assertEquals("全部", maskedDisplay.periodLabel)
        assertEquals("HK$****", maskedDisplay.formattedAmount)
        assertEquals("+19.79%", maskedDisplay.formattedRate)

        val usdSnapshot = snapshot.reprojectToCurrency("USD")
        assertEquals("USD", usdSnapshot.displayCurrency)
        assertEquals(64_280.50 / 7.80, usdSnapshot.cumulativePl ?: 0.0, 0.5)
        assertEquals(19.79, usdSnapshot.cumulativePlRatePercent ?: 0.0, 0.001)
        assertEquals(LongbridgeProfitPeriod.LAST_6M.key, usdSnapshot.cumulativePeriod)
    }

    @Test
    fun `fetchSnapshot discovers profit tool schema via tools_list and forwards period date range`() = runTest {
        var capturedToolName: String? = null
        var capturedArgs: JSONObject? = null
        installStandardMcpDispatcher(
            executionsResponseProvider = { okJsonEnvelope("{\"trades\":[]}") },
            includeUsPostMarket = false,
            toolsListResponseProvider = {
                JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("result", JSONObject().apply {
                        put("tools", JSONArray().apply {
                            put(JSONObject().apply {
                                put("name", "profit_analysis_summary")
                                put("inputSchema", JSONObject().apply {
                                    put("type", "object")
                                    put("properties", JSONObject().apply {
                                        put("begin_date", JSONObject().put("type", "string"))
                                        put("to_date", JSONObject().put("type", "string"))
                                    })
                                    put("required", JSONArray().put("begin_date").put("to_date"))
                                })
                            })
                        })
                    })
                }.toString()
            },
            profitAnalysisHandler = { tool, args ->
                capturedToolName = tool
                capturedArgs = args
                if (tool == "profit_analysis_summary" && args.has("begin_date") && args.has("to_date")) {
                    okJsonEnvelope(
                        """{"summary":{"sum_profit":"48200.00","sum_profit_rate":"0.1845","currency":"HKD"}}"""
                    )
                } else {
                    errorJsonEnvelope("missing required begin_date/to_date")
                }
            }
        )

        val res = provider.fetchSnapshot(
            "tok_test_abc",
            LongbridgeSettings(
                enabled = true,
                displayCurrency = "HKD",
                profitPeriod = LongbridgeProfitPeriod.LAST_6M.key
            )
        )
        assertTrue("Expected Success: $res", res is LongbridgeFetchResult.Success)
        val snap = (res as LongbridgeFetchResult.Success).snapshot
        assertEquals("profit_analysis_summary", capturedToolName)
        assertNotNull(capturedArgs)
        val expectedRange = LongbridgeProfitPeriod.LAST_6M.resolveDateRange()!!
        assertEquals(expectedRange.first, capturedArgs?.optString("begin_date"))
        assertEquals(expectedRange.second, capturedArgs?.optString("to_date"))
        assertEquals(48200.00, snap.cumulativePl ?: 0.0, 0.01)
        assertEquals(18.45, snap.cumulativePlRatePercent ?: 0.0, 0.01)
        assertEquals(LongbridgeProfitPeriod.LAST_6M.key, snap.cumulativePeriod)
    }

    @Test
    fun `parseProfitAnalysis handles Longbridge MCP TRUNCATED banner with nested brackets and _jq optimization`() = runTest {
        val rawWithTruncatedNotice =
            "[TRUNCATED — partial result, do not treat it as complete: /sublist/items kept the first 20 of 52 items. " +
                "The full result was 38420 bytes, over the client's tool-result size limit. " +
                "If the tool takes a date range or count, narrow it; otherwise select fields or a slice with _jq " +
                "(e.g. _jq `.sublist.items[20:]` returns the rest of /sublist/items).] " +
                """{"updated_at":"2026-12-01","sum_profit":"-9150.25","sum_profit_rate":"-0.7573","currency":"USD","invest_amount":"12082.73"}"""

        val parsed = provider.parseProfitAnalysis(rawWithTruncatedNotice)
        assertEquals(-9150.25, parsed.amount ?: 0.0, 0.01)
        assertEquals(-75.73, parsed.ratePercent ?: 0.0, 0.01)
        assertEquals("USD", parsed.currency)

        // 当 tools/list 暴露 start / end / _jq 时，自动携带 _jq="del(.sublist)" 与 yyyy-mm-dd 日期区间
        var capturedArgs: JSONObject? = null
        installStandardMcpDispatcher(
            executionsResponseProvider = { okJsonEnvelope("{\"trades\":[]}") },
            includeUsPostMarket = false,
            toolsListResponseProvider = {
                JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("result", JSONObject().apply {
                        put("tools", JSONArray().apply {
                            put(JSONObject().apply {
                                put("name", "profit_analysis")
                                put("inputSchema", JSONObject().apply {
                                    put("type", "object")
                                    put("properties", JSONObject().apply {
                                        put("start", JSONObject().put("type", "string"))
                                        put("end", JSONObject().put("type", "string"))
                                        put("_jq", JSONObject().put("type", "string"))
                                    })
                                })
                            })
                        })
                    })
                }.toString()
            },
            profitAnalysisHandler = { _, args ->
                capturedArgs = args
                okJsonEnvelope(
                    """{"sum_profit":"12800.00","sum_profit_rate":"0.1520","currency":"USD"}"""
                )
            }
        )

        val res = provider.fetchSnapshot(
            "tok_test_abc",
            LongbridgeSettings(
                enabled = true,
                displayCurrency = "HKD",
                profitPeriod = LongbridgeProfitPeriod.THIS_YEAR.key
            )
        )
        assertTrue("Expected Success: $res", res is LongbridgeFetchResult.Success)
        val snap = (res as LongbridgeFetchResult.Success).snapshot
        assertEquals("del(.sublist)", capturedArgs?.optString("_jq"))
        val expectedRange = LongbridgeProfitPeriod.THIS_YEAR.resolveDateRange()!!
        assertEquals(expectedRange.first, capturedArgs?.optString("start"))
        assertEquals(expectedRange.second, capturedArgs?.optString("end"))
        // 12800 USD * 7.78 = 99584 HKD
        assertEquals(12800.0 * 7.78, snap.cumulativePl ?: 0.0, 1.0)
        assertEquals(15.20, snap.cumulativePlRatePercent ?: 0.0, 0.01)
    }

    private fun installStandardMcpDispatcher(
        executionsResponseProvider: () -> String,
        includeUsPostMarket: Boolean,
        marketTemperatureProvider: (String) -> String = { mkt ->
            when (mkt) {
                "US" -> okJsonEnvelope("""{"temperature":70,"valuation":59,"sentiment":82}""")
                "HK" -> okJsonEnvelope("""{"temperature":46,"valuation":38,"sentiment":52}""")
                else -> okJsonEnvelope("""{"temperature":58,"valuation":49,"sentiment":66}""")
            }
        },
        toolsListResponseProvider: (() -> String)? = null,
        profitAnalysisHandler: ((String, JSONObject) -> String)? = null
    ) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                val reqJson = JSONObject(body)
                if (reqJson.optString("method") == "tools/list") {
                    val toolsResp = toolsListResponseProvider?.invoke() ?: JSONObject().apply {
                        put("jsonrpc", "2.0")
                        put("id", 1)
                        put("result", JSONObject().put("tools", JSONArray()))
                    }.toString()
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody(toolsResp)
                }
                val params = reqJson.optJSONObject("params") ?: JSONObject()
                val toolName = params.optString("name")
                val toolArgs = params.optJSONObject("arguments") ?: JSONObject()
                val respBody = when (toolName) {
                    "account_balance" -> okJsonEnvelope(
                        JSONObject().put(
                            "list",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("currency", "HKD")
                                    put("net_assets", "200000.00")
                                    put("total_cash", "45000.00")
                                    put("buy_power", "120000.00")
                                    put("risk_level", "0")
                                    put(
                                        "cash_infos",
                                        JSONArray().put(
                                            JSONObject().apply {
                                                put("currency", "HKD")
                                                put("available_cash", "45000.00")
                                            }
                                        )
                                    )
                                }
                            )
                        ).toString()
                    )

                    "stock_positions" -> okJsonEnvelope(
                        JSONObject().put(
                            "list",
                            JSONArray().put(
                                JSONObject().put(
                                    "stock_info",
                                    JSONArray().apply {
                                        put(JSONObject().apply {
                                            put("symbol", "0700.HK")
                                            put("symbol_name", "腾讯控股")
                                            put("market", "HK")
                                            put("currency", "HKD")
                                            put("quantity", "130")
                                            put("init_quantity", "100")
                                            put("cost_price", "360.0")
                                        })
                                        put(JSONObject().apply {
                                            put("symbol", "AAPL.US")
                                            put("symbol_name", "Apple")
                                            put("market", "US")
                                            put("currency", "USD")
                                            put("quantity", "10")
                                            put("init_quantity", "10")
                                            put("cost_price", "200.0")
                                        })
                                    }
                                )
                            )
                        ).toString()
                    )

                    "exchange_rate" -> okJsonEnvelope(
                        JSONObject().put(
                            "exchanges",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("base_currency", "HKD")
                                    put("other_currency", "USD")
                                    put("average_rate", "7.78")
                                }
                            )
                        ).toString()
                    )

                    "get_me" -> okJsonEnvelope(
                        JSONObject().apply {
                            put("account_no", "ACC-8801")
                            put("nickname", "港美主账户")
                            put("dc_region", "CN")
                        }.toString()
                    )

                    "quote" -> {
                        val reqSyms = reqJson.getJSONObject("params").optJSONObject("arguments")
                            ?.optJSONArray("symbols")?.let { arr ->
                                (0 until arr.length()).map { idx -> arr.getString(idx) }
                            }.orEmpty()
                        val listArr = JSONArray()
                        if (reqSyms.any { it == "0700.HK" || it == "AAPL.US" }) {
                            listArr.put(JSONObject().apply {
                                put("symbol", "0700.HK")
                                put("last_done", "412.00")
                                put("prev_close", "400.00")
                                put("timestamp", "1732435200")
                            })
                            listArr.put(JSONObject().apply {
                                put("symbol", "AAPL.US")
                                put("last_done", "225.00")
                                put("prev_close", "220.00")
                                put("timestamp", "1732435200")
                                if (includeUsPostMarket) {
                                    put("post_market", JSONObject().apply {
                                        put("last_done", "231.00")
                                        put("prev_close", "220.00")
                                        put("timestamp", "1732442400")
                                    })
                                }
                            })
                        }
                        if (reqSyms.any { it == ".IXIC.US" || it == "HSI.HK" || it == "000001.SH" }) {
                            listOf(
                                Triple(".IXIC.US", "19190.00", "19000.00"),
                                Triple(".SPX.US", "6000.00", "5970.00"),
                                Triple(".DJI.US", "44400.00", "44000.00"),
                                Triple("HSI.HK", "19900.00", "20000.00"),
                                Triple("HSTECH.HK", "4200.00", "4250.00"),
                                Triple("000001.SH", "3300.00", "3250.00"),
                                Triple("000300.SH", "3900.00", "3860.00")
                            ).forEach { (sym, last, prev) ->
                                listArr.put(JSONObject().apply {
                                    put("symbol", sym)
                                    put("last_done", last)
                                    put("prev_close", prev)
                                })
                            }
                        }
                        okJsonEnvelope(JSONObject().put("list", listArr).toString())
                    }

                    "market_temperature" -> {
                        val mkt = reqJson.getJSONObject("params").optJSONObject("arguments")
                            ?.optString("market").orEmpty().ifBlank { "US" }
                        marketTemperatureProvider(mkt)
                    }

                    "today_executions" -> executionsResponseProvider()
                    "fund_position_overview" -> okJsonEnvelope(JSONObject().put("list", JSONArray()).toString())
                    "profit_analysis", "profit_analysis_summary" -> profitAnalysisHandler?.invoke(toolName, toolArgs)
                        ?: okJsonEnvelope(
                            JSONObject().put(
                                "summary",
                                JSONObject().apply {
                                    put("sum_profit", "32500.00")
                                    put("sum_profit_rate", "0.1940")
                                    put("currency", "HKD")
                                }
                            ).toString()
                        )

                    else -> errorJsonEnvelope("unknown tool $toolName")
                }
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(respBody)
            }
        }
    }

    private fun okJsonEnvelope(payloadText: String): String {
        return JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("result", JSONObject().apply {
                put("isError", false)
                put("content", JSONArray().put(
                    JSONObject().apply {
                        put("type", "text")
                        put("text", payloadText)
                    }
                ))
            })
        }.toString()
    }

    private fun errorJsonEnvelope(errText: String): String {
        return JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("result", JSONObject().apply {
                put("isError", true)
                put("content", JSONArray().put(
                    JSONObject().apply {
                        put("type", "text")
                        put("text", errText)
                    }
                ))
            })
        }.toString()
    }
}
