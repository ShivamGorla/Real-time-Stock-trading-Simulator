package com.stocktrading.simulator.config;

import com.stocktrading.simulator.repository.UserRepository;
import com.stocktrading.simulator.service.StockSimUserPrincipal;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;

import java.util.List;

/**
 * Test-only accommodation allowing Spring Security {@code @WithMockUser} (un-erased mock
 * {@code UserDetails} not created by {@code DaoAuthenticationProvider}) without introducing
 * any bypass in production {@link CredentialFreshnessFilter}.
 */
public class TestCredentialFreshnessCustomizerFactory implements ContextCustomizerFactory {

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass,
                                                   List<ContextConfigurationAttributes> configAttributes) {
        return (ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) ->
                context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                        if (bean instanceof CredentialFreshnessFilter) {
                            UserRepository repo = context.getBean(UserRepository.class);
                            SessionRegistry registry = context.getBean(SessionRegistry.class);
                            return new CredentialFreshnessFilter(repo, registry) {
                                @Override
                                protected boolean isAllowedTestMockPrincipal(Authentication auth) {
                                    Object p = auth.getPrincipal();
                                    return !(p instanceof StockSimUserPrincipal)
                                            && p instanceof UserDetails ud
                                            && ud.getPassword() != null;
                                }
                            };
                        }
                        return bean;
                    }
                });
    }
}
