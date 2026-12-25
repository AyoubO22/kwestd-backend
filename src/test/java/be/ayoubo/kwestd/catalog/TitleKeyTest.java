package be.ayoubo.kwestd.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TitleKeyTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Call of Duty®: Modern Warfare® 2 | Call of Duty Modern Warfare 2 - Multiplayer
            Sid Meier's Civilization® V      | sid meiers civilization v
            Pokémon Snap                     | Pokemon Snap
            Heroes & Generals                | Heroes and Generals
            """)
    void sameGame(String a, String b) {
        assertThat(TitleKey.of(a)).isEqualTo(TitleKey.of(b));
    }

    @Test
    void keepsSequelsAndOtherScriptsApart() {
        assertThat(TitleKey.of("Portal")).isNotEqualTo(TitleKey.of("Portal 2"));
        assertThat(TitleKey.of("東方紅魔郷")).isEqualTo("東方紅魔郷");
        assertThat(TitleKey.of("™ !!!")).isEmpty();
    }
}
