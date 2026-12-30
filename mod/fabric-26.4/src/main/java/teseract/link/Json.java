package teseract.link;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Turns messages into JSON heads and back. */
public final class Json {
	private Json() {}

	/** Writes and reads records the way the core does: names with underscores, nothing for null. */
	public static final Gson GSON = new GsonBuilder()
			.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
			.disableHtmlEscaping()
			.registerTypeAdapter(Instant.class, new Times().nullSafe())
			.registerTypeAdapter(Actor.class, new Actors().nullSafe())
			.registerTypeAdapterFactory(new Enums())
			.registerTypeAdapterFactory(new Records())
			.create();

	private static final Map<String, Class<?>> TO_GAME = kinds(ToGame.class);
	private static final Map<String, Class<?>> ITEMS = kinds(Facts.StreamItem.class);

	/** What came out of a head: a message, or why there is none. */
	sealed interface Read {}

	record Known(ToGame message) implements Read {}

	/** A kind a later version added. Not an error. */
	record Unknown(String kind, @Nullable Long id) implements Read {}

	/** A known kind with wrong contents. */
	record Bad(String kind, @Nullable Long id, String problem) implements Read {}

	static Read read(JsonObject head) {
		String kind = head.get("type").getAsString();
		Class<?> type = TO_GAME.get(kind);
		Long id = head.get("id") instanceof JsonElement e && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : null;
		if (type == null) return new Unknown(kind, id);
		try {
			if (type == ToGame.StreamData.class) {
				Class<?> item = ITEMS.get(head.get("item").getAsString());
				if (item == null) return new Bad(kind, id, "unknown item");
				return new Known(new ToGame.StreamData(head.get("stream").getAsLong(), (Facts.StreamItem) GSON.fromJson(head, item),
						head.get("more").getAsBoolean()));
			}
			return new Known((ToGame) GSON.fromJson(head, type));
		} catch (RuntimeException e) {
			return new Bad(kind, id, String.valueOf(e.getMessage()));
		}
	}

	/** Fails if it is not an object with a {@code type}. */
	static JsonObject parse(String head) throws IOException {
		try {
			if (JsonParser.parseString(head) instanceof JsonObject object && object.get("type") instanceof JsonElement type
					&& type.isJsonPrimitive() && type.getAsJsonPrimitive().isString()) return object;
		} catch (JsonParseException e) {
			throw new IOException("a head that is not JSON", e);
		}
		throw new IOException("a head without a type");
	}

	static JsonObject write(ToCore message) {
		JsonObject head;
		if (message instanceof ToCore.Recording step) {
			head = GSON.toJsonTree(step.event()).getAsJsonObject();
			head.addProperty("event", kind(step.event().getClass()));
			head.addProperty("recording_id", step.recordingId().toString());
			head.addProperty("seq", step.seq());
		} else {
			head = GSON.toJsonTree(message).getAsJsonObject();
			// As they are, with every null: for a tool that means something else than leaving it out.
			if (message instanceof ToCore.ToolCall call && call.args() instanceof JsonElement args) head.add("args", args);
			if (message instanceof ToCore.Reply reply && reply.error() == null && reply.result() == null) head.add("result", new JsonObject());
		}
		head.addProperty("type", kind(message.getClass()));
		return head;
	}

	static JsonObject write(Handshake.Hello hello) {
		JsonObject head = GSON.toJsonTree(hello).getAsJsonObject();
		head.addProperty("type", "hello");
		return head;
	}

	static Handshake.Answer readAnswer(JsonObject head) throws IOException {
		try {
			return switch (head.get("type").getAsString()) {
				case "welcome" -> GSON.fromJson(head, Handshake.Welcome.class);
				case "refused" -> GSON.fromJson(head, Handshake.Refused.class);
				default -> throw new IOException("the core did not answer the hello");
			};
		} catch (JsonParseException e) {
			throw new IOException("the core's first words cannot be read", e);
		}
	}

	/** {@code GameState} is called {@code game_state}. */
	static String kind(Class<?> type) {
		return type.getSimpleName().replaceAll("(?<=.)([A-Z])", "_$1").toLowerCase(Locale.ROOT);
	}

	private static Map<String, Class<?>> kinds(Class<?> all) {
		Map<String, Class<?>> found = new HashMap<>();
		for (Class<?> type : all.getPermittedSubclasses()) {
			if (type.isInterface()) found.putAll(kinds(type));
			else found.put(kind(type), type);
		}
		return Map.copyOf(found);
	}

	private static final class Times extends TypeAdapter<Instant> {
		private static final DateTimeFormatter FORM = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

		@Override
		public void write(JsonWriter out, Instant value) throws IOException {
			out.value(FORM.format(value));
		}

		@Override
		public Instant read(JsonReader in) throws IOException {
			try {
				return Instant.parse(in.nextString());
			} catch (DateTimeParseException e) {
				throw new JsonParseException(e);
			}
		}
	}

	private static final class Actors extends TypeAdapter<Actor> {
		@Override
		public void write(JsonWriter out, Actor value) throws IOException {
			out.value(value.text());
		}

		@Override
		public Actor read(JsonReader in) throws IOException {
			return new Actor(in.nextString());
		}
	}

	/** Small letters on the wire. A value nobody knows is an error, not null. */
	private static final class Enums implements TypeAdapterFactory {
		@Override
		public <T> @Nullable TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
			Class<? super T> raw = type.getRawType();
			if (!raw.isEnum()) return null;
			Map<String, T> names = new HashMap<>();
			for (Object one : raw.getEnumConstants()) {
				@SuppressWarnings("unchecked") T value = (T) one;
				names.put(((Enum<?>) one).name().toLowerCase(Locale.ROOT), value);
			}
			return new TypeAdapter<T>() {
				@Override
				public void write(JsonWriter out, T value) throws IOException {
					out.value(((Enum<?>) value).name().toLowerCase(Locale.ROOT));
				}

				@Override
				public T read(JsonReader in) throws IOException {
					String name = in.nextString();
					T value = names.get(name);
					if (value == null) throw new JsonParseException(name + " is not a " + raw.getSimpleName());
					return value;
				}
			}.nullSafe();
		}
	}

	/** Makes sure that only parts marked {@code @Nullable} are ever null, so that nobody has to check later. */
	private static final class Records implements TypeAdapterFactory {
		@Override
		public <T> @Nullable TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
			Class<? super T> raw = type.getRawType();
			if (!raw.isRecord()) return null;
			List<Method> needed = new ArrayList<>();
			for (var part : raw.getRecordComponents()) {
				if (part.getType().isPrimitive() || part.getAnnotatedType().isAnnotationPresent(Nullable.class)) continue;
				part.getAccessor().setAccessible(true);
				needed.add(part.getAccessor());
			}
			TypeAdapter<T> plain = gson.getDelegateAdapter(this, type);
			return new TypeAdapter<T>() {
				@Override
				public void write(JsonWriter out, T value) throws IOException {
					plain.write(out, value);
				}

				@Override
				public T read(JsonReader in) throws IOException {
					T value = plain.read(in);
					if (value == null) return value;
					for (Method part : needed) {
						try {
							if (part.invoke(value) == null) throw new JsonParseException(raw.getSimpleName() + " without " + part.getName());
						} catch (IllegalAccessException | InvocationTargetException e) {
							throw new JsonParseException(e);
						}
					}
					return value;
				}
			};
		}
	}
}
