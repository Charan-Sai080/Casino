package com.casino.core;

import com.casino.core.controller.SessionController;
import com.casino.core.controller.WalletController;
import com.casino.core.fairness.FairnessController;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.fairness.SeedService;
import com.casino.core.game.GameSettlementService;
import com.casino.core.game.blackjack.BlackjackController;
import com.casino.core.game.blackjack.BlackjackGameEngine;
import com.casino.core.game.blackjack.BlackjackRoundRepository;
import com.casino.core.game.card.ProvablyFairDeckService;
import com.casino.core.game.dice.DiceBetRepository;
import com.casino.core.game.dice.DiceController;
import com.casino.core.game.dice.DiceGameEngine;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import com.casino.core.service.SessionService;
import com.casino.core.service.WalletService;
import com.casino.core.ws.GameEventPublisher;
import com.casino.core.ws.WebSocketConfig;
import com.casino.core.ws.WebSocketPresenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextBeforeModesTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(properties = {
		"spring.autoconfigure.exclude=" +
				"org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration," +
				"org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration," +
				"org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration," +
				"org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration," +
				"org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
				"org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration," +
				"org.springframework.boot.autoconfigure.session.SessionAutoConfiguration," +
				"org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
		"spring.cache.type=simple"
})
@Import(CasinoCoreApplicationTests.TestStubConfig.class)
@TestExecutionListeners(
		listeners = {
				DependencyInjectionTestExecutionListener.class,
				DirtiesContextBeforeModesTestExecutionListener.class,
				DirtiesContextTestExecutionListener.class
		},
		mergeMode = TestExecutionListeners.MergeMode.REPLACE_DEFAULTS
)
class CasinoCoreApplicationTests {

	@Autowired
	private ApplicationContext applicationContext;

	@Test
	void contextLoads() {
		assertNotNull(applicationContext.getBean(SessionController.class));
		assertNotNull(applicationContext.getBean(WalletController.class));
		assertNotNull(applicationContext.getBean(FairnessController.class));
		assertNotNull(applicationContext.getBean(DiceController.class));
		assertNotNull(applicationContext.getBean(BlackjackController.class));
		assertNotNull(applicationContext.getBean(SessionService.class));
		assertNotNull(applicationContext.getBean(WalletService.class));
		assertNotNull(applicationContext.getBean(SeedService.class));
		assertNotNull(applicationContext.getBean(GameSettlementService.class));
		assertNotNull(applicationContext.getBean(ProvablyFairDeckService.class));
		assertNotNull(applicationContext.getBean(DiceGameEngine.class));
		assertNotNull(applicationContext.getBean(BlackjackGameEngine.class));
		assertNotNull(applicationContext.getBean(WebSocketConfig.class));
		assertNotNull(applicationContext.getBean(WebSocketPresenceService.class));
		assertNotNull(applicationContext.getBean(GameEventPublisher.class));
	}

	@TestConfiguration
	static class TestStubConfig {
		@Bean
		AccountRepository accountRepository() {
			return stubRepo(AccountRepository.class);
		}

		@Bean
		WalletTransactionRepository walletTransactionRepository() {
			return stubRepo(WalletTransactionRepository.class);
		}

		@Bean
		GameSeedRepository gameSeedRepository() {
			return stubRepo(GameSeedRepository.class);
		}

		@Bean
		DiceBetRepository diceBetRepository() {
			return stubRepo(DiceBetRepository.class);
		}

		@Bean
		BlackjackRoundRepository blackjackRoundRepository() {
			return stubRepo(BlackjackRoundRepository.class);
		}

		@Bean
		StringRedisTemplate stringRedisTemplate() {
			return new StringRedisTemplate(stubRepo(RedisConnectionFactory.class));
		}

		@SuppressWarnings("unchecked")
		private static <T> T stubRepo(Class<T> repoInterface) {
			return (T) Proxy.newProxyInstance(
					repoInterface.getClassLoader(),
					new Class<?>[]{repoInterface},
					(proxy, method, args) -> switch (method.getName()) {
						case "hashCode" -> System.identityHashCode(proxy);
						case "equals" -> proxy == args[0];
						case "toString" -> repoInterface.getSimpleName() + "Stub";
						default -> null;
					}
			);
		}
	}
}
