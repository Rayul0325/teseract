package teseract.worker.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.authlib.services.MinecraftServicesDiscoveryService;
import com.mojang.renderpearl.api.device.GpuBackend;
import java.io.File;
import java.net.Proxy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.PreferredGraphicsApi;
import net.minecraft.client.main.GameConfig;
import net.minecraft.server.Services;
import net.minecraft.util.TimeSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.worker.HiddenWindow;
import teseract.worker.RecordedSkins;
import teseract.worker.Worker;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Shadow
	@Final
	public Options options;

	@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;initBackendSystem()Lnet/minecraft/util/TimeSource$NanoTimeSource;"))
	private TimeSource.NanoTimeSource teseract$startHidden(Operation<TimeSource.NanoTimeSource> original, @Local(argsOnly = true) GameConfig config) {
		if (!Worker.isActive()) return original.call();
		Worker.prepare(options);
		PreferredGraphicsApi forced = config.game.forcedGraphicsApi;
		return HiddenWindow.start(forced != null ? forced : options.preferredGraphicsBackend().get(), original::call);
	}

	@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/PreferredGraphicsApi;getBackendsToTry()[Lcom/mojang/renderpearl/api/device/GpuBackend;"))
	private GpuBackend[] teseract$backends(PreferredGraphicsApi wanted, Operation<GpuBackend[]> original) {
		GpuBackend[] all = original.call(wanted);
		return Worker.isActive() ? HiddenWindow.backends(all) : all;
	}

	/** Asks nobody on the internet which services there are: without an account none of them is of use. */
	@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/mojang/authlib/services/MinecraftServicesDiscoveryService;create(Ljava/net/Proxy;ZLjava/lang/String;)Lcom/mojang/authlib/services/MinecraftServicesDiscoveryService;"))
	private MinecraftServicesDiscoveryService teseract$noServices(Proxy proxy, boolean keys, String version, Operation<MinecraftServicesDiscoveryService> original) {
		return Worker.isActive() ? MinecraftServicesDiscoveryService.createOffline(proxy, version) : original.call(proxy, keys, version);
	}

	@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/Services;create(Lcom/mojang/authlib/services/MinecraftServicesDiscoveryService;Ljava/io/File;)Lnet/minecraft/server/Services;"))
	private Services teseract$recordedSkins(MinecraftServicesDiscoveryService services, File folder, Operation<Services> original) {
		Services all = original.call(services, folder);
		if (!Worker.isActive()) return all;
		return new Services(new RecordedSkins(), all.servicesKeySet(), all.profileRepository(), all.nameToIdCache(), all.profileResolver());
	}

	@Inject(method = "runTick", at = @At("TAIL"))
	private void teseract$rest(CallbackInfo info) {
		if (Worker.isActive()) Worker.afterFrame((Minecraft) (Object) this);
	}

	/** The world is closed by then, and everything on the graphics card is still there. */
	@Inject(method = "close", at = @At("HEAD"))
	private void teseract$threadsFirst(CallbackInfo info) {
		if (Worker.isActive()) Worker.beforeClose();
	}
}
