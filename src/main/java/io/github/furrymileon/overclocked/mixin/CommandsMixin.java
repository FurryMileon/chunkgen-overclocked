package io.github.furrymileon.overclocked.mixin;

import com.mojang.brigadier.CommandDispatcher;
import io.github.furrymileon.overclocked.StatusCommand;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Commands.class)
abstract class CommandsMixin {
    @Inject(method = "registerVanillaCommands", at = @At("RETURN"))
    private static void chunkgen$register(CommandDispatcher<CommandSourceStack> dispatcher,
                                          Commands.CommandSelection selection, CommandBuildContext context, CallbackInfo ci) {
        dispatcher.register(Commands.literal("chunkgen").then(Commands.literal("status")
                .executes(command -> StatusCommand.show(command.getSource()))));
    }
}
