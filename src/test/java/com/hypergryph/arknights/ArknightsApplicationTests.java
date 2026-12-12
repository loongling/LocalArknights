package com.hypergryph.arknights;

import com.hypergryph.arknights.auth.user;
import com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer;
import com.hypergryph.arknights.game.autochessRoom.RoomServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Mock MVC only: main() would connect to MySQL; the two Netty beans would open real ports. */
@AutoConfigureMockMvc
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {"spring.session.store-type=none", "spring.main.banner-mode=off",
                "logging.config=classpath:log4j2-test.xml"})
class ArknightsApplicationTests {
    @MockBean private RoomServer roomServer;
    @MockBean private AutoChessBattleServer battleServer;
    @Autowired private RequestMappingHandlerMapping mappings;
    @Autowired private MockMvc mvc;

    @Test
    void contextUsesIsolatedFixtureWithoutExternalServices() {
        assertThat(mockingDetails(roomServer).isMock()).isTrue();
        assertThat(mockingDetails(battleServer).isMock()).isTrue();
        assertThat(ArknightsApplication.serverConfig.containsKey("database")).isFalse();
        assertThat(ArknightsApplication.enableServer).isFalse();
    }

    @Test
    void authControllerIsNotShadowedByATestClass() throws Exception {
        String path = user.class.getName().replace('.', '/') + ".class";
        assertThat(Collections.list(user.class.getClassLoader().getResources(path))).hasSize(1);
        assertThat(user.class.getMethod("getUserInfo", String.class)).isNotNull();
    }

    // A 200 status by itself is not proof of a live route: fallback responses can also return 200.
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "/quest/battleStart, BattleStart",
            "/quest/battleFinish, BattleFinish",
            "/activity/confirmActivityMission, confirmActivityMission",
            "/activity/confirmActivityMissionList, confirmActivityMissionList",
            "/gacha/choosePoolUp, choosePoolUp",
            "/shop/buySkinGood, buySkinGood"
    })
    void postRouteResolvesToExpectedController(String path, String method) {
        var handlers = mappings.getHandlerMethods().entrySet().stream()
                .filter(e -> e.getKey().getPatternValues().contains(path))
                .filter(e -> e.getKey().getMethodsCondition().getMethods().contains(RequestMethod.POST))
                .map(e -> e.getValue().getMethod().getName())
                .toList();
        assertThat(handlers).containsExactly(method);
    }

    @Test
    void compatibilityFallbackIsNotARealSuccess() throws Exception {
        mvc.perform(post("/quest/unregisteredFixture"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Arknights-Fallback", "empty-delta"))
                .andExpect(jsonPath("$.result").value(0))
                .andExpect(jsonPath("$.playerDataDelta.modified").isEmpty())
                .andExpect(jsonPath("$.playerDataDelta.deleted").isEmpty());
    }

    @Test
    void telemetryMatchesPathSegmentsNotSimilarWords() throws Exception {
        mvc.perform(post("/event/fixture"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Arknights-Fallback", "empty-object"))
                .andExpect(content().json("{}", true));
        mvc.perform(post("/eventual-fixture"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("X-Arknights-Fallback"))
                .andExpect(jsonPath("$.statusCode").value(404));
    }
}
