package vn.nghetruyen.app.audio.localtts

import org.junit.Assert.assertEquals
import org.junit.Test

class VietnameseSpeechNormalizerTest {

    @Test
    fun spellsStandaloneLettersInPureVietnameseConsonantStyle() {
        assertEquals("gờ", VietnameseSpeechNormalizer.normalize("G"))
        assertEquals("gờ", VietnameseSpeechNormalizer.normalize("g"))
        assertEquals("bờ", VietnameseSpeechNormalizer.normalize("B"))
        assertEquals("cờ", VietnameseSpeechNormalizer.normalize("C"))
        assertEquals("dờ", VietnameseSpeechNormalizer.normalize("D"))
        assertEquals("đờ", VietnameseSpeechNormalizer.normalize("Đ"))
        assertEquals("ép", VietnameseSpeechNormalizer.normalize("F"))
        assertEquals("hờ", VietnameseSpeechNormalizer.normalize("H"))
        assertEquals("di", VietnameseSpeechNormalizer.normalize("J"))
        assertEquals("ca", VietnameseSpeechNormalizer.normalize("K"))
        assertEquals("lờ", VietnameseSpeechNormalizer.normalize("L"))
        assertEquals("mờ", VietnameseSpeechNormalizer.normalize("M"))
        assertEquals("nờ", VietnameseSpeechNormalizer.normalize("N"))
        assertEquals("pờ", VietnameseSpeechNormalizer.normalize("P"))
        assertEquals("cu", VietnameseSpeechNormalizer.normalize("Q"))
        assertEquals("rờ", VietnameseSpeechNormalizer.normalize("R"))
        assertEquals("sờ", VietnameseSpeechNormalizer.normalize("S"))
        assertEquals("tờ", VietnameseSpeechNormalizer.normalize("T"))
        assertEquals("vờ", VietnameseSpeechNormalizer.normalize("V"))
        assertEquals("vê kép", VietnameseSpeechNormalizer.normalize("W"))
        assertEquals("ích", VietnameseSpeechNormalizer.normalize("X"))
        assertEquals("dét", VietnameseSpeechNormalizer.normalize("Z"))
        assertEquals("á", VietnameseSpeechNormalizer.normalize("Ă"))
        assertEquals("ớ", VietnameseSpeechNormalizer.normalize("Â"))
        assertEquals("a", VietnameseSpeechNormalizer.normalize("A"))
        assertEquals("i", VietnameseSpeechNormalizer.normalize("I"))
        assertEquals("chữ gờ và chữ bờ", VietnameseSpeechNormalizer.normalize("chữ G và chữ B"))
        assertEquals("don't touch it's fine", VietnameseSpeechNormalizer.normalize("don't touch it's fine"))
    }

    @Test
    fun normalizesAlphanumericAndEnglishWithVietnameseNumbers() {
        assertEquals("năm gờ", VietnameseSpeechNormalizer.normalize("5G"))
        assertEquals("bốn gờ", VietnameseSpeechNormalizer.normalize("4G"))
        assertEquals("a một", VietnameseSpeechNormalizer.normalize("A1"))
        assertEquals("bờ hai", VietnameseSpeechNormalizer.normalize("B2"))
        assertEquals("ca mười hai", VietnameseSpeechNormalizer.normalize("K12"))
        assertEquals("gờ bảy", VietnameseSpeechNormalizer.normalize("G7"))
        assertEquals("Android mười bảy", VietnameseSpeechNormalizer.normalize("Android 17"))
        assertEquals("Android mười bảy", VietnameseSpeechNormalizer.normalize("Android17"))
        assertEquals("Facebook và YouTube", VietnameseSpeechNormalizer.normalize("Facebook và YouTube"))
        assertEquals("bốn ca", VietnameseSpeechNormalizer.normalize("4K"))
        assertEquals("mờ pờ ba", VietnameseSpeechNormalizer.normalize("MP3"))
    }

    @Test
    fun normalizesTechAndVietnameseMeasurementUnits() {
        assertEquals("mười gigabyte", VietnameseSpeechNormalizer.normalize("10GB"))
        assertEquals("mười gigabyte", VietnameseSpeechNormalizer.normalize("10 GB"))
        assertEquals("mười megabyte", VietnameseSpeechNormalizer.normalize("10MB"))
        assertEquals("mười megabyte", VietnameseSpeechNormalizer.normalize("10 MB"))
        assertEquals("năm trăm mười hai kilobyte", VietnameseSpeechNormalizer.normalize("512KB"))
        assertEquals("hai terabyte", VietnameseSpeechNormalizer.normalize("2TB"))
        assertEquals("một phẩy năm terabyte", VietnameseSpeechNormalizer.normalize("1.5TB"))
        assertEquals("năm trăm gam", VietnameseSpeechNormalizer.normalize("500g"))
        assertEquals("năm mươi ki lô gam", VietnameseSpeechNormalizer.normalize("50kg"))
        assertEquals("mười ki lô mét", VietnameseSpeechNormalizer.normalize("10km"))
        assertEquals("ba mươi bảy độ xê", VietnameseSpeechNormalizer.normalize("37°C"))
        assertEquals("âm năm độ xê", VietnameseSpeechNormalizer.normalize("-5°C"))
        assertEquals("một trăm phần trăm", VietnameseSpeechNormalizer.normalize("100%"))
        assertEquals("năm mươi nghìn", VietnameseSpeechNormalizer.normalize("50k"))
        assertEquals("hai triệu", VietnameseSpeechNormalizer.normalize("2tr"))
        assertEquals("một trăm nghìn đồng", VietnameseSpeechNormalizer.normalize("100.000đ"))
        assertEquals("năm mươi đô la", VietnameseSpeechNormalizer.normalize("$50"))
        assertEquals("năm nghìn mi li am pe giờ", VietnameseSpeechNormalizer.normalize("5000mAh"))
    }

    @Test
    fun normalizesVietnameseNumbersDecimalsVersionsAndFractions() {
        assertEquals("không", VietnameseSpeechNormalizer.normalize("0"))
        assertEquals("mười lăm", VietnameseSpeechNormalizer.normalize("15"))
        assertEquals("hai mươi mốt", VietnameseSpeechNormalizer.normalize("21"))
        assertEquals("hai mươi tư", VietnameseSpeechNormalizer.normalize("24"))
        assertEquals("hai mươi lăm", VietnameseSpeechNormalizer.normalize("25"))
        assertEquals("một trăm linh một", VietnameseSpeechNormalizer.normalize("101"))
        assertEquals("một trăm linh năm", VietnameseSpeechNormalizer.normalize("105"))
        assertEquals("một nghìn không trăm linh năm", VietnameseSpeechNormalizer.normalize("1005"))
        assertEquals("hai nghìn không trăm hai mươi sáu", VietnameseSpeechNormalizer.normalize("2026"))
        assertEquals("một triệu", VietnameseSpeechNormalizer.normalize("1.000.000"))
        assertEquals("một nghìn năm trăm", VietnameseSpeechNormalizer.normalize("1.500"))
        assertEquals("ba phẩy năm", VietnameseSpeechNormalizer.normalize("3,5"))
        assertEquals("ba phẩy năm", VietnameseSpeechNormalizer.normalize("3.5"))
        assertEquals("không phẩy không chín bảy hai", VietnameseSpeechNormalizer.normalize("0.0972"))
        assertEquals("âm mười hai", VietnameseSpeechNormalizer.normalize("-12"))
        assertEquals("mười đến hai mươi", VietnameseSpeechNormalizer.normalize("10-20"))
        assertEquals("một chấm bốn chấm bốn", VietnameseSpeechNormalizer.normalize("1.4.4"))
        assertEquals("vờ một chấm bốn chấm bốn", VietnameseSpeechNormalizer.normalize("v1.4.4"))
        assertEquals("một trên năm", VietnameseSpeechNormalizer.normalize("1/5"))
    }

    @Test
    fun normalizesVietnamesePhoneNumbers() {
        assertEquals(
            "không chín một hai, ba bốn năm, sáu bảy tám",
            VietnameseSpeechNormalizer.normalize("0912 345 678"),
        )
        assertEquals(
            "không chín một hai, ba bốn năm, sáu bảy tám",
            VietnameseSpeechNormalizer.normalize("0912.345.678"),
        )
        assertEquals(
            "không chín một hai, ba bốn năm, sáu bảy tám",
            VietnameseSpeechNormalizer.normalize("0912-345-678"),
        )
        assertEquals(
            "không chín một hai, ba bốn năm, sáu bảy tám",
            VietnameseSpeechNormalizer.normalize("0912345678"),
        )
        assertEquals(
            "không hai bốn, ba tám hai năm, một hai ba bốn",
            VietnameseSpeechNormalizer.normalize("024 3825 1234"),
        )
        assertEquals(
            "cộng tám bốn, chín một hai, ba bốn năm, sáu bảy tám",
            VietnameseSpeechNormalizer.normalize("+84 912 345 678"),
        )
        assertEquals(
            "một tám không không, một không chín không",
            VietnameseSpeechNormalizer.normalize("1800 1090"),
        )
    }

    @Test
    fun normalizesVietnameseDatesAndTimes() {
        assertEquals(
            "ngày hai mươi chín tháng mười hai năm hai nghìn không trăm hai mươi sáu",
            VietnameseSpeechNormalizer.normalize("29/12/2026"),
        )
        assertEquals(
            "ngày hai mươi chín tháng mười hai năm hai nghìn không trăm hai mươi sáu",
            VietnameseSpeechNormalizer.normalize("ngày 29/12/2026"),
        )
        assertEquals(
            "ngày hai mươi chín tháng mười hai năm hai nghìn không trăm hai mươi sáu",
            VietnameseSpeechNormalizer.normalize("2026-12-29"),
        )
        assertEquals(
            "hai mươi tháng mười",
            VietnameseSpeechNormalizer.normalize("20/10"),
        )
        assertEquals(
            "ngày một tháng năm",
            VietnameseSpeechNormalizer.normalize("ngày 1/5"),
        )
        assertEquals(
            "hai tháng chín",
            VietnameseSpeechNormalizer.normalize("02/09"),
        )
        assertEquals(
            "tháng tư năm hai nghìn không trăm hai mươi sáu",
            VietnameseSpeechNormalizer.normalize("4/2026"),
        )
        assertEquals(
            "bảy giờ mười ba phút",
            VietnameseSpeechNormalizer.normalize("07:13"),
        )
        assertEquals(
            "mười bốn giờ",
            VietnameseSpeechNormalizer.normalize("14:00"),
        )
        assertEquals(
            "mười bốn giờ ba mươi phút năm giây",
            VietnameseSpeechNormalizer.normalize("14:30:05"),
        )
        assertEquals(
            "tám giờ ba mươi",
            VietnameseSpeechNormalizer.normalize("8h30"),
        )
        assertEquals(
            "hai mươi tư giờ",
            VietnameseSpeechNormalizer.normalize("24h"),
        )
        assertEquals(
            "chín giờ ba mươi phút sáng",
            VietnameseSpeechNormalizer.normalize("9:30 AM"),
        )
        assertEquals(
            "ngày ba mươi tháng tư năm một nghìn chín trăm bảy mươi lăm",
            VietnameseSpeechNormalizer.normalize("ngày 30/4/1975"),
        )
        assertEquals(
            "một trăm phần trăm pin, còn mười hai phẩy năm gigabyte trống, mục hai trên mười",
            VietnameseSpeechNormalizer.normalize("100% pin, còn 12,5GB trống, mục 2/10"),
        )
    }

    @Test
    fun normalizesSymbolsPreservesTagsAndIsIdempotent() {
        assertEquals(
            "admin a còng gmail.com",
            VietnameseSpeechNormalizer.normalize("admin@gmail.com"),
        )
        assertEquals(
            "hai cộng hai bằng bốn",
            VietnameseSpeechNormalizer.normalize("2 + 2 = 4"),
        )
        assertEquals(
            "thăng một và gạch dưới",
            VietnameseSpeechNormalizer.normalize("#1 & _"),
        )
        assertEquals(
            "Xin chào <|emotion_1|> năm gờ và <en>gigabyte</en>.",
            VietnameseSpeechNormalizer.normalize("Xin chào <|emotion_1|> 5G và <en>gigabyte</en>."),
        )

        val samples = listOf(
            "G",
            "5G 10GB 10MB 500g 100%",
            "Android 17 phiên bản v1.4.4",
            "Gọi 0912 345 678 lúc 07:13 ngày 29/12/2026",
            "Giá 100.000đ, giảm 20%, nhiệt độ -5°C",
            "Xin chào <|emotion_2|> A1 B2 K12",
        )
        for (sample in samples) {
            val once = VietnameseSpeechNormalizer.normalize(sample)
            val twice = VietnameseSpeechNormalizer.normalize(once)
            assertEquals("Idempotency failed for: $sample", once, twice)
        }
    }

    @Test
    fun normalizesLongTechnicalFileNamesAndFullwidthSeparatorsWithoutHugeCardinals() {
        val sample = "Tệp\n\nrecord_1798375016102_8c1d459f-a948-4b4d-8b7d-153655ba42ed.wav\n2,0\u00A0MB ｜ 27 tháng 12 19:37"
        val normalized = normalizeLinesPreservingBoundaries(sample) { line ->
            VietnameseSpeechNormalizer.normalize(line)
        }
        val lines = normalized.split('\n')
        assertEquals(3, lines.size)
        assertEquals("Tệp", lines[0])
        assertEquals(
            "hai phẩy không megabyte, hai mươi bảy tháng mười hai mười chín giờ ba mươi bảy phút",
            lines[2],
        )
        org.junit.Assert.assertFalse(lines[1].contains("nghìn tỷ"))
        org.junit.Assert.assertFalse(lines[1].contains("gạch dưới"))
        org.junit.Assert.assertTrue(lines[1].contains("record"))
        org.junit.Assert.assertTrue(lines[1].endsWith("chấm wav"))
        assertEquals(normalized, normalizeLinesPreservingBoundaries(normalized) { VietnameseSpeechNormalizer.normalize(it) })
    }
}
