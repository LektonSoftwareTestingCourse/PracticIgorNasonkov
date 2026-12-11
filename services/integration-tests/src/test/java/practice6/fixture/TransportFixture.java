package practice6.fixture;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** Loaded only for Switch/Logger; Authorization intentionally has no AMQP dependencies. */
public final class TransportFixture implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        context.addBeanFactoryPostProcessor(factory -> {
            factory.registerSingleton("practice6JsonConverter", new Jackson2JsonMessageConverter());
            if (factory.containsBeanDefinition("deadLetterExchange")) {
                // Reconcile the Logger topic DLX with the Switch direct DLX in this test context only.
                var registry = (DefaultListableBeanFactory) factory;
                registry.removeBeanDefinition("deadLetterExchange");
                registry.registerBeanDefinition("deadLetterExchange",
                        new RootBeanDefinition(DirectExchange.class, TransportFixture::directDlx));
                registry.removeBeanDefinition("deadLetterBinding");
                registry.registerBeanDefinition("deadLetterBinding",
                        new RootBeanDefinition(Binding.class, TransportFixture::directDlxBinding));
            }
        });
    }

    public static DirectExchange directDlx() {
        return new DirectExchange("smp.transactions.dlx", true, false);
    }

    public static Binding directDlxBinding() {
        return new Binding("transaction-log-dlq", Binding.DestinationType.QUEUE,
                "smp.transactions.dlx", "transaction-log", null);
    }
}
