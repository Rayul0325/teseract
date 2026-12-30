package teseract.content;

import com.mojang.serialization.Codec;
import java.util.function.Function;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * A mod that adds one of everything, only for tests: blocks with states, a block entity, a creature with synched data, an item with a component, a particle, a sound, and a dimension with a biome (as data).
 * {@code -Dteseract.test.content} says which edition: {@code front} has other things registered before all of these, as if another mod came first; {@code updated} is a later version with one block fewer, one more in the
 * middle, one more property of the lamp and one more field of the creature; {@code wide} has a block with so many states that land takes more bits for each block.
 */
public final class Content implements ModInitializer {
	static final String EDITION = System.getProperty("teseract.test.content", "");
	static final boolean UPDATED = EDITION.equals("updated");

	static SimpleParticleType spark;
	static EntityType<Walker> walker;
	static BlockEntityType<MachineEntity> machine;

	static Identifier id(String name) {
		return Identifier.fromNamespaceAndPath("contenttest", name);
	}

	/** All its states are told apart by their numbers alone. */
	static final class Lamp extends Block {
		static final IntegerProperty LEVEL = IntegerProperty.create("level", 0, 3);
		static final BooleanProperty WARM = BooleanProperty.create("warm");

		Lamp(Properties properties) {
			super(properties);
		}

		@Override
		protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
			builder.add(BlockStateProperties.HORIZONTAL_FACING, LEVEL);
			if (UPDATED) builder.add(WARM);
		}
	}

	static final class Many extends Block {
		private static final IntegerProperty[] ALL = {IntegerProperty.create("a", 0, 31), IntegerProperty.create("b", 0, 31), IntegerProperty.create("c", 0, 31)};

		Many(Properties properties) {
			super(properties);
		}

		@Override
		protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
			builder.add(ALL);
		}
	}

	static final class Machine extends Block implements EntityBlock {
		Machine(Properties properties) {
			super(properties);
		}

		@Override
		public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
			return new MachineEntity(pos, state);
		}

		@Override
		public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
			if (level.isClientSide()) return null;
			// As mods do whose machines move: the angle is in a message of their own, and nowhere else.
			return (at, pos, _, _) -> {
				if (at.getGameTime() % 10 == 0) for (ServerPlayer player : ((ServerLevel) at).players()) ServerPlayNetworking.send(player, new Spin(pos, (int) (at.getGameTime() % 360) + 1));
			};
		}
	}

	/** {@code value} comes as the game sends it, {@code spin} only by the mod's own message. */
	public static final class MachineEntity extends BlockEntity {
		private int value;
		int spin;

		MachineEntity(BlockPos pos, BlockState state) {
			super(machine, pos, state);
		}

		@Override
		protected void loadAdditional(ValueInput in) {
			super.loadAdditional(in);
			value = in.getIntOr("value", 0);
		}

		@Override
		protected void saveAdditional(ValueOutput out) {
			super.saveAdditional(out);
			out.putInt("value", value);
		}

		@Override
		public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
			return saveCustomOnly(registries);
		}

		@Override
		public Packet<ClientGamePacketListener> getUpdatePacket() {
			return ClientboundBlockEntityDataPacket.create(this);
		}

		/** For the tests, which do not know this class. */
		@Override
		public String toString() {
			return "value " + value + " spin " + (spin != 0);
		}
	}

	public static final class Walker extends Pig {
		private static final EntityDataAccessor<Boolean> NEW = UPDATED ? SynchedEntityData.defineId(Walker.class, EntityDataSerializers.BOOLEAN) : null;
		private static final EntityDataAccessor<Integer> MARK = SynchedEntityData.defineId(Walker.class, EntityDataSerializers.INT);

		Walker(EntityType<? extends Pig> type, Level level) {
			super(type, level);
		}

		@Override
		protected void defineSynchedData(SynchedEntityData.Builder builder) {
			super.defineSynchedData(builder);
			if (NEW != null) builder.define(NEW, false);
			builder.define(MARK, 0);
		}

		@Override
		protected void readAdditionalSaveData(ValueInput in) {
			super.readAdditionalSaveData(in);
			entityData.set(MARK, in.getIntOr("Mark", 0));
		}

		@Override
		protected void addAdditionalSaveData(ValueOutput out) {
			super.addAdditionalSaveData(out);
			out.putInt("Mark", entityData.get(MARK));
		}

		@Override
		public String toString() {
			return "mark " + entityData.get(MARK);
		}
	}

	record Spin(BlockPos pos, int angle) implements CustomPacketPayload {
		static final Type<Spin> TYPE = new Type<>(id("spin"));
		static final StreamCodec<RegistryFriendlyByteBuf, Spin> CODEC = StreamCodec.composite(BlockPos.STREAM_CODEC, Spin::pos, ByteBufCodecs.VAR_INT, Spin::angle, Spin::new);

		@Override
		public Type<Spin> type() {
			return TYPE;
		}
	}

	private static Block block(String name, Function<BlockBehaviour.Properties, Block> make) {
		Block block = Registry.register(BuiltInRegistries.BLOCK, id(name), make.apply(BlockBehaviour.Properties.of().strength(1).setId(ResourceKey.create(Registries.BLOCK, id(name)))));
		Registry.register(BuiltInRegistries.ITEM, id(name), new BlockItem(block, new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id(name)))));
		return block;
	}

	private static EntityType<Walker> creature(String name) {
		EntityType<Walker> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, id(name), EntityType.Builder.of(Walker::new, MobCategory.CREATURE).sized(0.9F, 0.9F).build(ResourceKey.create(Registries.ENTITY_TYPE, id(name))));
		FabricDefaultAttributeRegistry.register(type, Pig.createAttributes());
		return type;
	}

	private static void item(String name) {
		Registry.register(BuiltInRegistries.ITEM, id(name), new Item(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id(name)))));
	}

	private static SimpleParticleType particle(String name) {
		return Registry.register(BuiltInRegistries.PARTICLE_TYPE, id(name), FabricParticleTypes.simple(true));
	}

	private static void sound(String name) {
		Registry.register(BuiltInRegistries.SOUND_EVENT, id(name), SoundEvent.createVariableRangeEvent(id(name)));
	}

	private static void component(String name) {
		Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE, id(name), DataComponentType.<Integer>builder().persistent(Codec.INT).networkSynchronized(ByteBufCodecs.VAR_INT).build());
	}

	@Override
	public void onInitialize() {
		if (EDITION.equals("front")) {
			block("other_block", Block::new);
			block("other_lamp", Lamp::new);
			item("other_item");
			creature("other_creature");
			particle("other_particle");
			sound("other_sound");
			component("other_component");
		}
		if (EDITION.equals("wide")) block("many", Many::new);
		block("marble", Block::new);
		if (UPDATED) block("basalt_tiles", Block::new);
		block("lamp", Lamp::new);
		if (!UPDATED) block("slate", Block::new);
		Block machines = block("machine", Machine::new);
		block("last", Block::new);
		machine = Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, id("machine"), FabricBlockEntityTypeBuilder.create(MachineEntity::new, machines).build());
		component("charge");
		item("wand");
		walker = creature("walker");
		spark = particle("spark");
		sound("ding");
		PayloadTypeRegistry.clientboundPlay().register(Spin.TYPE, Spin.CODEC);
	}
}
