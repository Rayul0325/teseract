package teseract.record.mixin;

import net.minecraft.client.entity.ClientAvatarState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What makes the view swing while walking. A replay sets it, because a player from the outside does not know how far it has walked. */
@Mixin(ClientAvatarState.class)
public interface AvatarAccess {
	@Accessor("walkDist")
	float teseract$walked();

	@Accessor("walkDist")
	void teseract$walked(float distance);

	@Accessor("bob")
	float teseract$bob();

	@Accessor("bob")
	void teseract$bob(float strength);
}
