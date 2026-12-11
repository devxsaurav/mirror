import { memo, useEffect, useRef, useState } from "react";
import { Film } from "lucide-react";
import { proxyImg } from "@mirror/client";

export interface MediaImageProps {
  proxyBaseUrl: string;
  src: string;
  alt?: string;
  className?: string;
  eager?: boolean;
  fallbackLabel?: string;
}

export const MediaImage = memo(function MediaImage({
  proxyBaseUrl,
  src,
  alt = "",
  className = "",
  eager = false,
  fallbackLabel,
}: MediaImageProps) {
  const resolved = proxyImg(proxyBaseUrl, src);
  const imgRef = useRef<HTMLImageElement | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setFailed(false);
    const el = imgRef.current;
    if (el && el.complete && el.naturalWidth > 0) {
      setLoaded(true);
    } else {
      setLoaded(false);
    }
  }, [resolved]);

  if (!resolved || failed) {
    return (
      <div className="w-full h-full bg-[#131318] flex flex-col items-center justify-center gap-1.5 p-3 text-center">
        <Film className="h-4 w-4 text-white/15" />
        {fallbackLabel && (
          <span className="text-[11px] font-medium text-[#838391] line-clamp-2">
            {fallbackLabel}
          </span>
        )}
      </div>
    );
  }

  return (
    <div className="relative w-full h-full overflow-hidden bg-[#131318]">
      <img
        ref={imgRef}
        src={resolved}
        alt={alt}
        loading={eager ? "eager" : "lazy"}
        decoding="async"
        onLoad={() => setLoaded(true)}
        onError={() => setFailed(true)}
        className={`w-full h-full object-cover transition-opacity duration-150 ease-out ${
          loaded ? "opacity-100" : "opacity-0"
        } ${className}`}
      />
    </div>
  );
});
