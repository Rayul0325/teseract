package teseract.record.mixin;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.resources.server.DownloadedPackSource;
import net.minecraft.client.resources.server.PackReloadConfig;
import net.minecraft.server.packs.repository.Pack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.record.PacksInUse;

/** Remembers which files the game really uses, which is only sure after it has loaded them. */
@Mixin(DownloadedPackSource.class)
abstract class DownloadedPackSourceMixin implements PacksInUse {
	@Shadow
	private PackReloadConfig.@Nullable Callbacks pendingReload;

	@Unique
	private List<Path> teseract$loading = List.of(), teseract$inUse = List.of();

	@Inject(method = "loadRequestedPacks", at = @At("RETURN"))
	private void teseract$loads(List<PackReloadConfig.IdAndPath> packs, CallbackInfoReturnable<@Nullable List<Pack>> info) {
		teseract$loading = info.getReturnValue() == null ? List.of() : packs.stream().map(PackReloadConfig.IdAndPath::path).toList();
	}

	@Inject(method = "onReloadSuccess", at = @At("HEAD"))
	private void teseract$loaded(CallbackInfo info) {
		if (pendingReload != null) teseract$inUse = teseract$loading;
	}

	@Inject(method = "onRecoveryFailure", at = @At("HEAD"))
	private void teseract$failed(CallbackInfo info) {
		if (pendingReload != null) teseract$inUse = List.of();
	}

	@Override
	public List<Path> teseract$inUse() {
		return teseract$inUse;
	}
}
