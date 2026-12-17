package de.felix.lifeplugin.mode;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ModeCodecTest {
    private static ModeDefinition sample() {
        return new ModeDefinition("example", "Example", "A safe mode", "DIAMOND", 3, 10, true, true, 1, true,
                1440, true, true);
    }

    @Test
    void roundTripsAllFieldsWithoutCoercion() {
        var mode = sample();
        JsonObject encoded = ModeCodec.toJson(mode);
        assertEquals(ModeCodec.FIELDS, encoded.keySet());
        assertEquals(mode, ModeCodec.fromJson(ModeCodec.parseJson(encoded.toString())));
        assertTrue(encoded.get("starting-lives").getAsJsonPrimitive().isNumber());
        assertTrue(encoded.get("ban-on-zero").getAsJsonPrimitive().isBoolean());
        assertEquals(1440, encoded.get("ban-minutes").getAsInt());
        assertTrue(encoded.get("allow-revive").getAsBoolean());
        assertTrue(encoded.get("life-items").getAsBoolean());
    }

    @Test
    void fieldsAddedIn22AreOptionalAndDefaultToTheOldBehaviour() {
        JsonObject old = ModeCodec.toJson(sample());
        ModeCodec.OPTIONAL_FIELDS.forEach(old::remove);
        assertEquals(ModeCodec.REQUIRED_FIELDS, old.keySet());
        ModeDefinition decoded = ModeCodec.fromJson(old);
        assertEquals(0, decoded.banMinutes());
        assertFalse(decoded.allowRevive());
        assertFalse(decoded.lifeItems());
        assertEquals(ModeCodec.FIELDS, ModeCodec.toJson(decoded).keySet());
        for (String required : ModeCodec.REQUIRED_FIELDS) {
            JsonObject incomplete = ModeCodec.toJson(sample());
            incomplete.remove(required);
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(incomplete), required);
        }
    }

    @Test
    void rejectsUnknownMissingAndExecutableOptions() {
        JsonObject missing = ModeCodec.toJson(sample());
        missing.remove("name");
        assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(missing));
        JsonObject executable = ModeCodec.toJson(sample());
        executable.addProperty("commands", "op attacker");
        assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(executable));
        assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(null));
    }

    @Test
    void rejectsPrimitiveTypeCoercionNullAndOutOfRangeNumbers() {
        for (String field : new String[]{"starting-lives", "max-lives", "steal-amount", "ban-minutes"}) {
            JsonObject object = ModeCodec.toJson(sample());
            object.addProperty(field, "3");
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(object));
            object.addProperty(field, 1.5);
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(object));
            object.addProperty(field, 9_223_372_036_854_775_807L);
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(object));
        }
        for (String field : new String[]{"ban-on-zero", "allow-revive", "life-items"}) {
            JsonObject object = ModeCodec.toJson(sample());
            object.addProperty(field, "false");
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(object), field);
            object.addProperty(field, 0);
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(object), field);
            object.add(field, JsonNull.INSTANCE);
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(object), field);
        }
        for (int minutes : new int[]{-1, ModeDefinition.MAX_BAN_MINUTES + 1}) {
            JsonObject object = ModeCodec.toJson(sample());
            object.addProperty("ban-minutes", minutes);
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(object), String.valueOf(minutes));
        }
        JsonObject numberName = ModeCodec.toJson(sample());
        numberName.addProperty("name", 42);
        assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(numberName));
    }

    @Test
    void strictJsonRejectsDuplicateKeysCommentsTrailingValuesAndOversizedDocuments() {
        for (String input : new String[]{"{\"x\":1,\"x\":2}", "{/*comment*/\"x\":1}", "{\"x\":1} {}",
                "{x:1}", "{\"x\":NaN}", "[]", "{\"x\":1,}", "{\"x\":\"unterminated}"}) {
            assertThrows(IllegalArgumentException.class, () -> ModeCodec.parseJson(input), input);
        }
        assertThrows(IllegalArgumentException.class, () -> ModeCodec.parseJson(" ".repeat(262_145)));
        assertThrows(IllegalArgumentException.class, () -> ModeCodec.parseJson("{\"x\":" + "[".repeat(18)
                + "0" + "]".repeat(18) + "}"));
    }

    @Test
    void legacyFieldsNeverBecomeAnOnlineSchema() {
        assertThrows(IllegalArgumentException.class, () -> ModeCodec.fromJson(ModeCodec.parseJson("""
                {"steal-on-kill":true,"steal-amount":1,"max-lives":10,"icon":"DIAMOND","description":"Old"}
                """)));
    }
}
