package io.github.furrymileon.overclocked;

import io.github.furrymileon.overclocked.dh.DeferredLods;
import io.github.furrymileon.overclocked.gpu.GpuStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;

public final class StatusCommand {
    public static int show(CommandSourceStack source) {
        var message = Component.empty().append(Component.literal("Chunkgen Overclocked").withStyle(ChatFormatting.GOLD));
        for (var initial : Overclocked.registry().statuses()) {
            var status = Suspensions.status(initial);
            var group = status.group();
            var line = Component.literal(group.mod() + " / " + group.id() + ": ");
            line.append(switch (status.state()) {
                case ON -> Component.literal("on" + Suspensions.hooks(group.id())).withStyle(ChatFormatting.GREEN);
                case OFF -> Component.literal("off").withStyle(ChatFormatting.GRAY);
                case SUSPENDED -> Component.literal("suspended").withStyle(ChatFormatting.YELLOW);
            });
            if (group.id().equals(Registry.GPU_TERRAIN)) {
                line.append(Component.literal(GpuStatus.describe(status.state() == Registry.State.ON)).withStyle(ChatFormatting.GRAY));
            }
            if (status.reason() != null) line.append(Component.literal(" — " + status.reason()).withStyle(ChatFormatting.GRAY));
            if (group.id().equals("c2me.mod-calls") && status.state() == Registry.State.ON)
                line.append(Component.literal(" (" + ModCalls.summary() + ")"));
            message.append("\n").append(line);
        }
        for (var level : source.getServer().getAllLevels()) {
            var backlog = DeferredLods.get(level);
            if (backlog != null) message.append("\nDH LODs " + level.dimension().identifier() + ": " + backlog.status());
        }
        source.sendSystemMessage(message);
        return 1;
    }
}
