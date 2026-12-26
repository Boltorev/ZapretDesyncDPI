package com.zapret.byedpi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeConfigTest {
    @Test
    fun whitelistGetsDesyncAndBlacklistIsPassthrough() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("youtube.com", "x.com"),
            blacklist = listOf("sberbank.ru", "x.com")
        )
        // youtube.com -> default OOB3 (SNI-relative), x.com is blacklisted so passthrough.
        assertTrue(cfg.contains("[hosts.\"youtube.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"sberbank.ru\"]\nprimitives = []"))
        assertTrue(cfg.contains("[hosts.\"x.com\"]\nprimitives = []"))
        assertFalse(cfg.contains("[hosts.\"x.com\"]\nprimitives = [{ type = \"tlsrec\""))
        // A blacklisted parent also blocks synthetic special rules for its subdomains.
        assertFalse(cfg.contains("[hosts.\"api.x.com\"]"))
        assertTrue(cfg.contains("default = []"))
        assertFalse(cfg.contains("[supercell_dns]"))
    }

    @Test
    fun parentBlacklistCoversWhitelistedSubdomain() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("youtube.com", "example.ru"),
            blacklist = listOf("ru")
        )
        assertTrue(cfg.contains("[hosts.\"youtube.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"ru\"]\nprimitives = []"))
        assertFalse(cfg.contains("[hosts.\"example.ru\"]"))
    }

    @Test
    fun perHostPresetKeepsWebOobAndUsesFixedForXApiAndSplitForYtimg() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("x.com", "api.twitter.com", "i.ytimg.com", "pbs.twimg.com", "discord.com"),
            blacklist = emptyList()
        )
        assertTrue(cfg.contains("[hosts.\"x.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"api.twitter.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
        // Synthetic rules for X app endpoints under a whitelisted parent domain.
        assertTrue(cfg.contains("[hosts.\"api.x.com\"]\nprimitives = [{ type = \"oob_fixed\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"chat-ws.x.com\"]\nprimitives = [{ type = \"oob_fixed\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"i.ytimg.com\"]\nprimitives = [{ type = \"split\", pos = 1 }]"))
        assertTrue(cfg.contains("[hosts.\"pbs.twimg.com\"]\nprimitives = [{ type = \"oob_fixed\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"discord.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
    }

    @Test
    fun tlsrecPresetKeepsMediaTlsRecAndUsesOobFixedForXApi() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT_TLSREC",
            whitelist = listOf("x.com", "googlevideo.com", "discord.com"),
            blacklist = emptyList()
        )
        assertTrue(cfg.contains("[hosts.\"x.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"api.x.com\"]\nprimitives = [{ type = \"oob_fixed\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"chat-ws.x.com\"]\nprimitives = [{ type = \"oob_fixed\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"googlevideo.com\"]\nprimitives = [{ type = \"tlsrec\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"discord.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
    }

    @Test
    fun xSpecialSubdomainsAreOnlyAddedWhenParentIsWhitelisted() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("youtube.com"),
            blacklist = emptyList()
        )
        assertFalse(cfg.contains("[hosts.\"api.x.com\"]"))
        assertFalse(cfg.contains("[hosts.\"twimg.com\"]"))
    }

    @Test
    fun blacklistedXApiIsNotOverriddenBySyntheticRule() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("x.com"),
            blacklist = listOf("api.x.com")
        )
        assertTrue(cfg.contains("[hosts.\"x.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]"))
        assertTrue(cfg.contains("[hosts.\"api.x.com\"]\nprimitives = []"))
    }

    @Test
    fun simplePresetAppliesItsPrimitiveToWhitelist() {
        val cfg = NativeConfig.build(
            presetName = "SPLIT1",
            whitelist = listOf("example.com"),
            blacklist = listOf("bank.example")
        )
        assertTrue(cfg.contains("name = \"SPLIT1\""))
        assertTrue(cfg.contains("[hosts.\"example.com\"]\nprimitives = [{ type = \"split\", pos = 1 }]"))
        assertTrue(cfg.contains("[hosts.\"bank.example\"]\nprimitives = []"))
    }

    @Test
    fun unknownPresetFallsBackToPerHost() {
        assertEquals("PER_HOST_YT", NativeConfig.resolvePresetName(null))
        assertEquals("PER_HOST_YT", NativeConfig.resolvePresetName("AUTOPILOT_CUSTOM"))
        assertEquals("OOB3", NativeConfig.resolvePresetName("OOB3"))
    }

    @Test
    fun supercellSectionAndDotBlockFlagArePorted() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("example.com"),
            blacklist = emptyList(),
            supercell = mapOf(
                "game.clashofclans.com" to listOf("81.17.20.86"),
                "game.brawlstarsgame.com" to listOf("62.233.36.83", "not-an-ip", "62.233.36.84")
            ),
            blockDot = true
        )
        assertTrue(cfg.contains("dns_block_dot = true"))
        assertTrue(cfg.contains("[supercell_dns]"))
        assertTrue(cfg.contains("\"game.clashofclans.com\" = [\"81.17.20.86\"]"))
        assertTrue(cfg.contains("\"game.brawlstarsgame.com\" = [\"62.233.36.83\", \"62.233.36.84\"]"))
    }

    @Test
    fun domainNormalizationStripsZapretSyntax() {
        assertEquals("dns.google", NativeConfig.normalizeDomain(" ^DNS.Google "))
        assertEquals("discord.com", NativeConfig.normalizeDomain("*.discord.com"))
        assertEquals(null, NativeConfig.normalizeDomain("# comment"))
        assertEquals(null, NativeConfig.normalizeDomain("bad domain"))
    }

    @Test
    fun newPrimitivePresetsSerializeToToml() {
        val disoob = NativeConfig.build("DISOOB3", listOf("example.com"), emptyList())
        assertTrue(disoob.contains("primitives = [{ type = \"disoob\", pos = 3 }]"))
        val multi = NativeConfig.build("TLSREC_MULTI", listOf("example.com"), emptyList())
        assertTrue(multi.contains("primitives = [{ type = \"tlsrec_n\", positions = [1, 3] }]"))
        val fake = NativeConfig.build("FAKE_DYNAMIC", listOf("example.com"), emptyList())
        assertTrue(fake.contains("type = \"fake_hello\""))
        assertTrue(fake.contains("sni = \"www.google.com\""))
        assertTrue(fake.contains("randomize = true"))
        assertTrue(NativeConfig.presetNames.containsAll(listOf("DISOOB3", "TLSREC_MULTI", "DISORDER_N", "FAKE_DYNAMIC", "OOB_FIXED4")))
        assertEquals("DISOOB3", NativeConfig.resolvePresetName("DISOOB3"))
    }

    @Test
    fun autoFallbacksAreGeneratedForPerHostGroups() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("discord.com", "youtube.com", "instagram.com", "googlevideo.com"),
            blacklist = emptyList(),
            autoFallbacks = true
        )
        assertTrue(cfg.contains("[hosts.\"discord.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]\nfallbacks = ["))
        assertTrue(cfg.contains("[hosts.\"youtube.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]\nfallbacks = ["))
        assertTrue(cfg.contains("[hosts.\"instagram.com\"]\nprimitives = [{ type = \"disoob\", pos = 3 }]\nfallbacks = ["))
        assertTrue(cfg.contains("{ type = \"disoob\", pos = 3 }"))
        assertTrue(cfg.contains("{ type = \"fake_hello\""))
        assertTrue(cfg.contains("{ type = \"disorder_n\", positions = [1, 3] }"))
        assertTrue(cfg.contains("{ type = \"tlsrec_n\", positions = [1, 3] }"))
    }

    @Test
    fun selectedVariantChangesPrimaryAndKeepsOthersAsFallbacks() {
        val cfg = NativeConfig.build(
            presetName = "PER_HOST_YT",
            whitelist = listOf("discord.com", "example.com"),
            blacklist = emptyList(),
            indices = NativeConfig.VariantIndices(discord = 1),
            autoFallbacks = true
        )
        assertTrue(
            cfg.contains(
                "[hosts.\"discord.com\"]\n" +
                    "primitives = [{ type = \"disoob\", pos = 3 }]\n" +
                    "fallbacks = [[{ type = \"oob\", pos = 3 }]"
            )
        )
        assertTrue(cfg.contains("[hosts.\"example.com\"]\nprimitives = [{ type = \"oob\", pos = 3 }]\nfallbacks = ["))
        assertTrue(NativeConfig.variantCount(NativeConfig.Group.DISCORD) >= 8)
        assertEquals(
            "disoob:3",
            NativeConfig.variantLabel(NativeConfig.Group.DISCORD, 1)
        )
    }
}
