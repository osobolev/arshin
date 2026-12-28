package arshin;

import arshin.dto.VerifyInfo;
import freemarker.cache.FileTemplateLoader;
import freemarker.core.HTMLOutputFormat;
import freemarker.template.Configuration;
import io.javalin.Javalin;
import io.javalin.config.RoutesConfig;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;
import io.javalin.rendering.template.JavalinFreemarker;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.http.HttpHost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import smalljson.JSONFactory;
import smalljson.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public final class WebApp {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebApp.class);

    private static String normalize(String param) {
        if (param == null)
            return null;
        String trimmed = param.trim();
        if (trimmed.isEmpty())
            return null;
        return trimmed;
    }

    private static Integer tryParse(String str) {
        if (str == null || str.isEmpty())
            return null;
        return Integer.valueOf(str);
    }

    private static void setupProxy(Properties props, HttpClientBuilder builder) {
        String host = props.getProperty("proxy.host");
        String port = props.getProperty("proxy.port");
        if (host == null || port == null)
            return;

        HttpHost proxy = HttpHost.create(URI.create(host + ":" + port));
        builder.setProxy(proxy);

        String user = props.getProperty("proxy.user");
        String password = props.getProperty("proxy.password");
        if (user != null) {
            BasicCredentialsProvider creds = new BasicCredentialsProvider();
            creds.setCredentials(new AuthScope(proxy), new UsernamePasswordCredentials(user, password == null ? null : password.toCharArray()));
            builder.setDefaultCredentialsProvider(creds);
        }
    }

    private static String ip(Context ctx) {
        String realIP = ctx.header("X-Real-IP");
        if (realIP != null)
            return realIP;
        return ctx.ip();
    }

    private static int hash(String str) {
        int hash = 0;
        for (int i = 0; i < str.length(); i++) {
            char ch = str.charAt(i);
            hash = (hash << 5) - hash + ch;
        }
        return hash;
    }

    private static void sendEmail(Properties arshinProps, String text) throws MessagingException {
        String protocol = arshinProps.getProperty("send.protocol", "smtps");
        String host = arshinProps.getProperty("send.host", "smtp.yandex.ru");
        String port = arshinProps.getProperty("send.port", "465");
        String starttls = arshinProps.getProperty("send.starttls", "false");
        String from = arshinProps.getProperty("send.from", "fgisgost@yandex.ru");
        String to = arshinProps.getProperty("send.to", "mail-csm@yandex.ru");
        String login = arshinProps.getProperty("send.login");
        String password = arshinProps.getProperty("send.password");

        Properties props = new Properties();
        props.setProperty("mail.transport.protocol", protocol);
        props.setProperty("mail.transport.protocol.rfc822", protocol);
        props.setProperty("mail." + protocol + ".host", host);
        props.setProperty("mail." + protocol + ".port", port);
        props.setProperty("mail." + protocol + ".starttls.enable", starttls);
        props.setProperty("mail." + protocol + ".auth", String.valueOf(login != null));
        Session session = Session.getInstance(props);

        MimeMessage message = new MimeMessage(session);
        message.setFrom(from);
        message.addRecipient(Message.RecipientType.TO, new InternetAddress(to));
        message.setSubject("ЦСМ: заказ звонка/услуги");
        message.setText(text, "UTF-8");
        Transport.send(message, login, password);
    }

    private static boolean sendRequest(Properties arshinProps, JSONObject object) {
        String fio = object.opt("fio", String.class);
        String phone = object.opt("phone", String.class);
        Long ts = object.opt("ts", Long.class);
        Integer hash = object.opt("hash", Integer.class);
        if (fio == null || phone == null || ts == null || hash == null)
            return false;
        String str = fio + ts + phone;
        if (hash(str) != hash.intValue())
            return false;
        LOGGER.info("APPLICATION: '{}', {}", fio, phone);
        try {
            sendEmail(arshinProps, String.format(
                "%s оставил (-а) заявку в компанию ЦСМ\nКонтактный телефон: %s",
                fio.trim().isEmpty() ? "Житель" : fio, phone
            ));
        } catch (MessagingException ex) {
            LOGGER.error("Cannot send request", ex);
        }
        return true;
    }

    public static void main(String[] args) {
        LOGGER.info("================= STARTING ARSHIN SERVER =================");
        try {
            Path propFile = Paths.get("arshin.properties");
            Properties props = new Properties();
            if (Files.exists(propFile)) {
                try (BufferedReader rdr = Files.newBufferedReader(propFile)) {
                    props.load(rdr);
                }
            }

            Supplier<CloseableHttpClient> client = new ExpiredSupplier<>(6, TimeUnit.HOURS, () -> {
                HttpClientBuilder builder = HttpClients.custom();
                builder.setUserAgent(Download.USER_AGENT);
                setupProxy(props, builder);
                PoolingHttpClientConnectionManager cman = new PoolingHttpClientConnectionManager();
                cman.setMaxTotal(50);
                return builder.setConnectionManager(cman).build();
            });

            Configuration ftlConfig = new Configuration(Configuration.VERSION_2_3_33);
            ftlConfig.setOutputFormat(HTMLOutputFormat.INSTANCE);
            ftlConfig.setDefaultEncoding("UTF-8");
            ftlConfig.setTemplateLoader(new FileTemplateLoader(new File("web")));

            Javalin app = Javalin.create(cfg -> {
                cfg.startup.showJavalinBanner = false;
                cfg.staticFiles.add("web/public", Location.EXTERNAL);
                cfg.fileRenderer(new JavalinFreemarker(ftlConfig));
                RoutesConfig routes = cfg.routes;
                routes.get("/arshin/aiis/html", ctx -> {
                    String num = normalize(ctx.queryParam("num"));
                    LOGGER.info("Request {} for {} from {}", ctx.endpoint().path, num, ip(ctx));
                    if (num == null) {
                        throw new BadRequestResponse();
                    }
                    Download.NumInfo info = Download.getNumInfo(client.get(), num, prc -> {});
                    Map<String, Object> params = new HashMap<>();
                    params.put("num", num);
                    params.put("regInfo", info.regInfo());
                    params.put("verifyInfo", info.verifyInfo());
                    ctx.render("result.ftl", params);
                });
                routes.get("/arshin/counter/html", ctx -> {
                    String serial = normalize(ctx.queryParam("serial"));
                    String yearStr = normalize(ctx.queryParam("year"));
                    String monthStr = normalize(ctx.queryParam("month"));
                    LOGGER.info("Request {} for {}/{}/{} from {}", ctx.endpoint().path, serial, yearStr, monthStr, ip(ctx));
                    if (serial == null) {
                        throw new BadRequestResponse();
                    }
                    Integer year;
                    Integer month;
                    try {
                        year = tryParse(yearStr);
                        month = tryParse(monthStr);
                    } catch (NumberFormatException ex) {
                        throw new BadRequestResponse();
                    }
                    VerifyFilter filter = new VerifyFilter(null, year, month, serial);
                    VerifyInfo verifyInfo = Download.listVerifyItems(client.get(), filter, 100, prc -> {});
                    Map<String, Object> params = new HashMap<>();
                    params.put("serial", serial);
                    params.put("verifyInfo", verifyInfo);
                    ctx.render("result2.ftl", params);
                });
                routes.post("/arshin/apply", ctx -> {
                    String body = ctx.body();
                    JSONObject object = JSONFactory.JSON.parseObject(body);
                    if (!sendRequest(props, object)) {
                        throw new BadRequestResponse();
                    }
                });
            });

            int port = Integer.parseInt(props.getProperty("port", "8080"));
            app.start("localhost", port);
        } catch (Exception ex) {
            LOGGER.error("Startup error", ex);
        }
    }
}
