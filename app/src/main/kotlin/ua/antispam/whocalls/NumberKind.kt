package ua.antispam.whocalls

import android.content.Context
import java.util.Locale

/**
 * A short plain description of a number from its code alone, no network: "Mobile · Kyivstar", "City · Kyiv",
 * "Foreign · Poland", "Toll-free". Mobile numbers can have moved to another operator, so the operator is the one the
 * code was issued to. Nothing is looked up and nothing is stored.
 */
internal object NumberKind {
    // Operator by the two digits after +380 (the code as issued; numbers can be ported).
    private val OPERATORS = mapOf(
        "39" to "Київстар", "67" to "Київстар", "68" to "Київстар", "96" to "Київстар", "97" to "Київстар", "98" to "Київстар",
        "50" to "Vodafone", "66" to "Vodafone", "95" to "Vodafone", "99" to "Vodafone",
        "63" to "lifecell", "73" to "lifecell", "93" to "lifecell",
        "91" to "3Mob", "92" to "Інтертелеком", "94" to "Інтертелеком",
    )
    private val OPERATORS_EN = mapOf("Київстар" to "Kyivstar", "Інтертелеком" to "Intertelecom")

    // City codes: digits after +380 -> (Ukrainian, English). The longest match wins.
    private val CITIES = mapOf(
        "44" to ("Київ" to "Kyiv"), "32" to ("Львів" to "Lviv"), "48" to ("Одеса" to "Odesa"), "56" to ("Дніпро" to "Dnipro"),
        "57" to ("Харків" to "Kharkiv"), "61" to ("Запоріжжя" to "Zaporizhzhia"), "62" to ("Донецьк" to "Donetsk"),
        "64" to ("Луганськ" to "Luhansk"), "65" to ("Крим" to "Crimea"), "69" to ("Севастополь" to "Sevastopol"),
        "45" to ("Київська область" to "Kyiv region"),
        "412" to ("Житомир" to "Zhytomyr"), "432" to ("Вінниця" to "Vinnytsia"), "462" to ("Чернігів" to "Chernihiv"),
        "472" to ("Черкаси" to "Cherkasy"), "512" to ("Миколаїв" to "Mykolaiv"), "522" to ("Кропивницький" to "Kropyvnytskyi"),
        "532" to ("Полтава" to "Poltava"), "542" to ("Суми" to "Sumy"), "552" to ("Херсон" to "Kherson"),
        "312" to ("Ужгород" to "Uzhhorod"), "332" to ("Луцьк" to "Lutsk"), "342" to ("Івано-Франківськ" to "Ivano-Frankivsk"),
        "352" to ("Тернопіль" to "Ternopil"), "362" to ("Рівне" to "Rivne"), "372" to ("Чернівці" to "Chernivtsi"),
        "382" to ("Хмельницький" to "Khmelnytskyi"),
    )

    // Calling code -> ISO country codes (an ambiguous code lists both countries).
    private val COUNTRIES = mapOf(
        "1" to listOf("US", "CA"), "7" to listOf("RU", "KZ"), "20" to listOf("EG"), "27" to listOf("ZA"), "30" to listOf("GR"),
        "31" to listOf("NL"), "32" to listOf("BE"), "33" to listOf("FR"), "34" to listOf("ES"), "36" to listOf("HU"),
        "39" to listOf("IT"), "40" to listOf("RO"), "41" to listOf("CH"), "43" to listOf("AT"), "44" to listOf("GB"),
        "45" to listOf("DK"), "46" to listOf("SE"), "47" to listOf("NO"), "48" to listOf("PL"), "49" to listOf("DE"),
        "52" to listOf("MX"), "54" to listOf("AR"), "55" to listOf("BR"), "56" to listOf("CL"), "57" to listOf("CO"),
        "60" to listOf("MY"), "61" to listOf("AU"), "62" to listOf("ID"), "63" to listOf("PH"), "64" to listOf("NZ"),
        "65" to listOf("SG"), "66" to listOf("TH"), "81" to listOf("JP"), "82" to listOf("KR"), "84" to listOf("VN"),
        "86" to listOf("CN"), "90" to listOf("TR"), "91" to listOf("IN"), "92" to listOf("PK"), "98" to listOf("IR"),
        "212" to listOf("MA"), "213" to listOf("DZ"), "216" to listOf("TN"), "351" to listOf("PT"), "352" to listOf("LU"),
        "353" to listOf("IE"), "354" to listOf("IS"), "355" to listOf("AL"), "356" to listOf("MT"), "357" to listOf("CY"),
        "358" to listOf("FI"), "359" to listOf("BG"), "370" to listOf("LT"), "371" to listOf("LV"), "372" to listOf("EE"),
        "373" to listOf("MD"), "374" to listOf("AM"), "375" to listOf("BY"), "376" to listOf("AD"), "377" to listOf("MC"),
        "378" to listOf("SM"), "381" to listOf("RS"), "382" to listOf("ME"), "383" to listOf("XK"), "385" to listOf("HR"),
        "386" to listOf("SI"), "387" to listOf("BA"), "389" to listOf("MK"), "420" to listOf("CZ"), "421" to listOf("SK"),
        "423" to listOf("LI"), "880" to listOf("BD"), "886" to listOf("TW"), "961" to listOf("LB"), "962" to listOf("JO"),
        "964" to listOf("IQ"), "965" to listOf("KW"), "966" to listOf("SA"), "971" to listOf("AE"), "972" to listOf("IL"),
        "974" to listOf("QA"), "992" to listOf("TJ"), "993" to listOf("TM"), "994" to listOf("AZ"), "995" to listOf("GE"),
        "996" to listOf("KG"), "998" to listOf("UZ"),
    )

    /** A kind of number, before it is put into words. */
    sealed interface Kind {
        data class Mobile(val operator: String?) : Kind
        data class City(val region: Pair<String, String>?) : Kind
        data object TollFree : Kind
        data object Premium : Kind
        data class Foreign(val isoCodes: List<String>) : Kind
        data object UkrainianOther : Kind
    }

    /** The kind of [key] (a canonical key), or null when nothing is known. */
    fun kindOf(key: String?): Kind? {
        if (key.isNullOrEmpty()) return null
        if (key.startsWith("380") && key.length == 12) {
            val rest = key.substring(3)
            return when {
                rest.startsWith("800") -> Kind.TollFree
                rest.startsWith("900") -> Kind.Premium
                NumberNormalizer.isUkrainianLandline(key) -> Kind.City(listOf(3, 2).firstNotNullOfOrNull { CITIES[rest.take(it)] })
                OPERATORS.containsKey(rest.take(2)) -> Kind.Mobile(OPERATORS[rest.take(2)])
                rest.startsWith("9") || rest.startsWith("7") -> Kind.Mobile(null)
                else -> Kind.UkrainianOther
            }
        }
        for (len in listOf(3, 2, 1)) {
            COUNTRIES[key.take(len)]?.let { return Kind.Foreign(it) }
        }
        return null
    }

    /** "Mobile · Kyivstar", "City · Kyiv", "Foreign · Poland"... in the language of [context]; null if unknown. */
    fun describe(context: Context, key: String?): String? {
        val kind = kindOf(key) ?: return null
        val ukrainian = context.resources.configuration.locales[0].language == "uk"
        val locale = if (ukrainian) Locale.forLanguageTag("uk") else Locale.ENGLISH
        fun join(type: Int, detail: String?) = context.getString(type) + (detail?.let { " · $it" } ?: "")
        return when (kind) {
            is Kind.Mobile -> join(R.string.kind_mobile, kind.operator?.let { if (ukrainian) it else OPERATORS_EN[it] ?: it })
            is Kind.City -> join(R.string.kind_city, kind.region?.let { if (ukrainian) it.first else it.second })
            Kind.TollFree -> context.getString(R.string.kind_toll_free)
            Kind.Premium -> context.getString(R.string.kind_premium)
            Kind.UkrainianOther -> context.getString(R.string.kind_ukraine_other)
            is Kind.Foreign -> join(R.string.kind_foreign, kind.isoCodes.joinToString(" / ") { Locale.Builder().setRegion(it).build().getDisplayCountry(locale) })
        }
    }
}
