package io.confluent.intellijplugin.core.connection.tunnel;

import com.intellij.openapi.project.Project;
import com.intellij.remote.RemoteCredentials;
import com.intellij.ssh.ConnectionBuilder;
import com.intellij.ssh.RemoteCredentialsUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Java on purpose: a Kotlin call to {@code connectionBuilder} that omits default arguments compiles to the synthetic
 * {@code connectionBuilder$default} helper, whose signature changed in 2026.3 (new {@code SshBackendLibrary} parameter)
 * and breaks with NoSuchMethodError. Java binds to the fixed-signature 2-arg overload, present in 2026.1 through 2026.3.
 */
final class SshConnectionBuilders {
    private SshConnectionBuilders() {
    }

    static @NotNull ConnectionBuilder create(@NotNull RemoteCredentials credentials, @Nullable Project project) {
        return RemoteCredentialsUtil.connectionBuilder(credentials, project);
    }
}
