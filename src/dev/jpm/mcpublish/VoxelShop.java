package dev.jpm.mcpublish;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <a href="https://voxel.shop">voxel.shop</a> (formerly Polymart): posts an update of a resource
 * ({@code POST /v1/doPostUpdate}), then uploads the jar to the URL it answers with. The changelog is sent as HTML.
 */
final class VoxelShop extends Store {
    /**
     * The keys it takes besides {@link Store#COMMON_KEYS}.
     */
    static final Set<String> KEYS = Set.of("resource", "tag");

    private final String resource;

    VoxelShop(Config.StoreConfig config, Context context) {
        super(config, context);
        config.allow(KEYS);
        resource = config.required("resource", "\"1234\" (the resource's ID)");
        config.oneOf("tag", "release", "release", "beta", "snapshot");
    }

    @Override
    protected List<String> usualTokens() {
        return List.of("VOXELSHOP_KEY", "VOXELSHOP_TOKEN", "POLYMART_KEY");
    }

    @Override
    public String describe() {
        return "voxel.shop resource " + resource;
    }

    private Map<String, Object> update(Release release) {
        String inferred = switch (release.channel()) {
            case "alpha" -> "snapshot";
            case "beta" -> "beta";
            default -> "release";
        };
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("product", resource);
        body.put("version", release.version());
        body.put("file_name", release.file().getFileName().toString());
        body.put("tag", config.oneOf("tag", inferred, "release", "beta", "snapshot"));
        body.put("update_title", title(release));
        String changelog = changelog(release);
        body.put(
                "update_description", changelog.isBlank() ? Markdown.escape(title(release)) : Markdown.html(changelog));
        return body;
    }

    @Override
    public Map<String, Object> preview(Release release) {
        return update(release);
    }

    @Override
    public String publish(Release release) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("api_key", token());
        body.putAll(update(release));
        Map<String, Object> answer = context.http()
                .send(Http.request(api("https://api.voxel.shop/v1") + "/doPostUpdate")
                        .header("Content-Type", "application/json")
                        .POST(Http.json(body))
                        .build())
                .expect("voxel.shop refused the update")
                .json();
        Object url = null;
        if (answer.get("response") instanceof Map<?, ?> response
                && response.get("upload") instanceof Map<?, ?> upload)
            url = upload.get("url");
        if (!(url instanceof String uploadUrl))
            throw new McPublishException(
                    "voxel.shop sent no upload URL for the update:\n" + Http.abbreviate(answer.toString()));
        Http.Multipart form = new Http.Multipart().file("file", release.file());
        context.http()
                .send(Http.request(uploadUrl).header("Content-Type", form.contentType()).PUT(form.body()).build())
                .expect("voxel.shop refused the file");
        return "https://voxel.shop/resource/" + resource;
    }
}
