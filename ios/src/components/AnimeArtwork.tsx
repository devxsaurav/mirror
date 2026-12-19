import { useState } from "react";
import { proxyImg } from "@mirror/client";
import { isPortraitPosterUrl } from "../layout";

interface AnimeArtworkProps {
  proxyBaseUrl: string;
  wide: string;
  poster: string;
  eager?: boolean;
}

export function AnimeArtwork(props: AnimeArtworkProps) {
  return <ArtworkImage key={JSON.stringify([props.wide, props.poster])} {...props} />;
}

function ArtworkImage({ proxyBaseUrl, wide, poster, eager }: AnimeArtworkProps) {
  const [failed, setFailed] = useState("");
  if (failed && failed === poster) return null;
  const image = wide && wide !== failed ? wide : poster;
  const src = proxyImg(proxyBaseUrl, image);
  if (!src || image === failed) return null;
  const portrait = isPortraitPosterUrl(image) || (image === poster && !image.includes("/banner/"));
  return (
    <div className="relative h-full w-full overflow-hidden bg-[#111115]" aria-hidden="true">
      {portrait && (
        <img src={src} alt="" loading={eager ? "eager" : "lazy"}
          className="absolute inset-0 h-full w-full object-cover blur-xl opacity-35" />
      )}
      <img key={src} src={src} alt="" loading={eager ? "eager" : "lazy"}
        onError={() => setFailed(image)}
        className={`relative h-full w-full ${portrait ? "object-contain" : "object-cover"}`} />
    </div>
  );
}
