import type {NextConfig} from "next";
import {API_BASE_URL} from "./src/lib/api/config";

const nextConfig: NextConfig = {
    output: "standalone",
    // The API returns image URLs relative to the site ("/media/<file>"), but the backend stores and serves the
    // files. The development server passes them on to it. In production the reverse proxy (deploy/Caddyfile) does
    // that before a request reaches Next.js.
    async rewrites() {
        if (process.env.NODE_ENV !== "development") {
            return [];
        }
        return [{source: "/media/:file*", destination: `${API_BASE_URL}/media/:file*`}];
    },
};

export default nextConfig;
