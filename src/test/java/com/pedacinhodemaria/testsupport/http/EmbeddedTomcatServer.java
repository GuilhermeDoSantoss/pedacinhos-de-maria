package com.pedacinhodemaria.testsupport.http;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServlet;
import org.apache.catalina.Context;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tomcat descartável em LOOPBACK, porta aleatória, com um filtro e um servlet de teste. Não é um
 * contexto Spring: não inicializa MongoDB, segurança nem nenhum componente operacional, e só
 * aceita conexões de 127.0.0.1 (compatível com o isolamento de rede da S35).
 *
 * maxSwallowSize espelha o valor declarado em application.yml (2 MiB), que determina quanto corpo
 * não lido o Tomcat aceita descartar depois de responder antes de fechar a conexão.
 */
public final class EmbeddedTomcatServer implements AutoCloseable {

    private final Tomcat tomcat;
    private final Path baseDir;
    private final int port;

    public EmbeddedTomcatServer(Filter filter, String urlPattern, HttpServlet servlet, int maxSwallowSizeBytes) {
        try {
            baseDir = Files.createTempDirectory("tomcat-s38");
            tomcat = new Tomcat();
            tomcat.setBaseDir(baseDir.toString());
            tomcat.setPort(0);
            Connector connector = tomcat.getConnector();
            AbstractHttp11Protocol<?> protocol = (AbstractHttp11Protocol<?>) connector.getProtocolHandler();
            protocol.setAddress(InetAddress.getLoopbackAddress());
            protocol.setMaxSwallowSize(maxSwallowSizeBytes);

            Context context = tomcat.addContext("", baseDir.toString());
            Tomcat.addServlet(context, "probe", servlet);
            context.addServletMappingDecoded("/*", "probe");

            FilterDef definition = new FilterDef();
            definition.setFilterName("filter-under-test");
            definition.setFilter(filter);
            context.addFilterDef(definition);
            FilterMap mapping = new FilterMap();
            mapping.setFilterName("filter-under-test");
            mapping.addURLPattern(urlPattern);
            context.addFilterMap(mapping);

            tomcat.start();
            port = connector.getLocalPort();
        } catch (Exception ex) {
            throw new IllegalStateException("Não foi possível iniciar o Tomcat de teste em loopback", ex);
        }
    }

    public int port() {
        return port;
    }

    @Override
    public void close() {
        try {
            tomcat.stop();
            tomcat.destroy();
        } catch (Exception ex) {
            throw new IllegalStateException("Falha ao encerrar o Tomcat de teste", ex);
        } finally {
            try {
                Files.deleteIfExists(baseDir.resolve("work"));
            } catch (IOException ignored) {
                // diretório temporário: limpeza best-effort
            }
        }
    }
}
