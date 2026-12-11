package practice6.fixture;

import org.springframework.boot.SpringApplication;

/** Explicit test-only transport adapters; never packaged into any production service. */
public final class IntegrationServiceLauncher {
    private IntegrationServiceLauncher() {
    }

    public static void main(String[] args) throws ClassNotFoundException {
        Class<?> applicationClass = Class.forName(System.getProperty("practice6.application"));
        SpringApplication application = new SpringApplication(applicationClass);
        if (applicationClass.getName().equals("com.processing.Application")
                || applicationClass.getName().equals("com.processing.transactionlogger.Application")) {
            application.addInitializers(TransportFixture::install);
        }
        application.run(args);
    }
}
