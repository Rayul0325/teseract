package spike.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Minecraft.class)
public interface MinecraftAccess {
	@Invoker("startAttack") boolean spike$attack();

	@Invoker("continueAttack") void spike$continueAttack(boolean down);

	@Invoker("startUseItem") void spike$use();
}
