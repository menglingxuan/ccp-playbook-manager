package ac.web.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** MVC tweaks: simple view controllers for the static pages and shell model flags. */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final ShellModelInterceptor shellModelInterceptor;
    private final MaintenanceInterceptor maintenanceInterceptor;

    public WebConfig(ShellModelInterceptor shellModelInterceptor,
            MaintenanceInterceptor maintenanceInterceptor) {
        this.shellModelInterceptor = shellModelInterceptor;
        this.maintenanceInterceptor = maintenanceInterceptor;
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/about").setViewName("about");
        registry.addViewController("/products").setViewName("products");
        registry.addViewController("/meta").setViewName("meta");
        registry.addViewController("/resources").setViewName("resources");
        registry.addViewController("/archives").setViewName("archives");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // the maintenance check runs first: a page must not be rendered from a database being replaced
        registry.addInterceptor(maintenanceInterceptor);
        registry.addInterceptor(shellModelInterceptor);
    }
}
