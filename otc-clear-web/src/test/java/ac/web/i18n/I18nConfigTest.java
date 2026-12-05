package ac.web.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import ac.core.config.AppProperties;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** The configured default language of a browser without the {@code lang} cookie. */
class I18nConfigTest {

    private static I18nConfig config(String defaultLocale) {
        AppProperties properties = new AppProperties();
        properties.getUi().setDefaultLocale(defaultLocale);
        return new I18nConfig(properties);
    }

    @Test
    void theConfiguredLocaleWins() {
        assertThat(config("en").configuredDefault()).isEqualTo(Locale.ENGLISH);
        assertThat(config("zh-HK").configuredDefault()).isEqualTo(Locale.forLanguageTag("zh-HK"));
        assertThat(config("zh-CN").configuredDefault()).isEqualTo(Locale.SIMPLIFIED_CHINESE);
        // the tag is matched case insensitively and tolerates surrounding blanks
        assertThat(config(" EN ").configuredDefault()).isEqualTo(Locale.ENGLISH);
    }

    @Test
    void anUnsupportedLocaleFallsBackToSimplifiedChinese() {
        assertThat(config("fr").configuredDefault()).as("unknown language")
                .isEqualTo(I18nConfig.DEFAULT_LOCALE);
        assertThat(config("").configuredDefault()).as("empty value")
                .isEqualTo(I18nConfig.DEFAULT_LOCALE);
        assertThat(config(null).configuredDefault()).as("missing value")
                .isEqualTo(I18nConfig.DEFAULT_LOCALE);
    }

    @Test
    void theShippedDefaultsAreSimplifiedChineseAndTheLightTheme() {
        AppProperties shipped = new AppProperties();
        assertThat(shipped.getUi().getDefaultLocale()).isEqualTo("zh-CN");
        assertThat(shipped.getUi().getDefaultTheme()).isEqualTo("light");
        assertThat(config(shipped.getUi().getDefaultLocale()).configuredDefault())
                .isEqualTo(I18nConfig.DEFAULT_LOCALE);
    }
}
