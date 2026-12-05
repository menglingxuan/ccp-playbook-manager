package ac.web.i18n;

import ac.core.config.AppProperties;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.CookieLocaleResolver;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;

/**
 * Wires the three supported locales: Simplified Chinese, Hong Kong Simplified Chinese and English.
 *
 * <p>The choice is stored in the {@code lang} cookie and can also be switched with a
 * {@code ?lang=} query parameter; the browser UI reloads after changing it. A browser that carries no
 * cookie starts with {@code app.ui.default-locale}.
 */
@Configuration
public class I18nConfig implements WebMvcConfigurer {

    public static final String LANG_COOKIE = "lang";
    public static final Locale DEFAULT_LOCALE = Locale.SIMPLIFIED_CHINESE;

    /** Locales the bundles cover, in the order the selector lists them. */
    private static final List<Locale> SUPPORTED = List.of(Locale.SIMPLIFIED_CHINESE,
            Locale.forLanguageTag("zh-HK"), Locale.ENGLISH);

    private final AppProperties properties;

    public I18nConfig(AppProperties properties) {
        this.properties = properties;
    }

    @Bean
    public MessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }

    @Bean
    public LocaleResolver localeResolver() {
        CookieLocaleResolver resolver = new CookieLocaleResolver(LANG_COOKIE);
        resolver.setDefaultLocale(configuredDefault());
        resolver.setCookieMaxAge(Duration.ofDays(365));
        resolver.setCookiePath("/");
        resolver.setCookieSameSite("Lax");
        return resolver;
    }

    /**
     * Locale a fresh browser starts with, taken from {@code app.ui.default-locale}.
     *
     * <p>Only the locales the bundles cover are accepted; anything else falls back to Simplified
     * Chinese so a typo cannot leave the UI without translations.
     */
    public Locale configuredDefault() {
        String tag = properties.getUi().getDefaultLocale();
        if (tag == null || tag.isBlank()) {
            return DEFAULT_LOCALE;
        }
        Locale requested = Locale.forLanguageTag(tag.trim());
        for (Locale supported : SUPPORTED) {
            if (supported.toLanguageTag().equalsIgnoreCase(requested.toLanguageTag())) {
                return supported;
            }
        }
        return DEFAULT_LOCALE;
    }

    @Bean
    public LocaleChangeInterceptor localeChangeInterceptor() {
        LocaleChangeInterceptor interceptor = new LocaleChangeInterceptor();
        interceptor.setParamName(LANG_COOKIE);
        return interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(localeChangeInterceptor());
    }
}
