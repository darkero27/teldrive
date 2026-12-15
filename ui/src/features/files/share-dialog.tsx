import {
  Button,
  Input,
  Label,
  ListBox,
  Select,
  TextField,
} from "@heroui/react";
import { useEffect, useState, type ReactNode } from "react";
import { toast } from "sonner";
import { $api } from "@/api/client";
import { userMessage } from "@/api/errors";
import type { FileEntry } from "@/api/types";
import { AppDialog } from "@/components/dialogs/app-dialog";
import { copyText } from "@/features/files/download";
import { newIdempotencyKey } from "@/features/shared/idempotency";
import { useAppLocale } from "@/lib/locale";

type ExpirationMode = "never" | "1h" | "1d" | "7d" | "30d" | "custom";

const DURATION_UNITS: Record<string, number> = {
  ms: 1,
  s: 1000,
  m: 60 * 1000,
  h: 60 * 60 * 1000,
  d: 24 * 60 * 60 * 1000,
  w: 7 * 24 * 60 * 60 * 1000,
  M: 30 * 24 * 60 * 60 * 1000,
  y: 365 * 24 * 60 * 60 * 1000,
};

export function ShareDialog({
  file,
  onOpenChange,
}: {
  file?: FileEntry;
  onOpenChange: (open: boolean) => void;
}) {
  const [customSlug, setCustomSlug] = useState("");
  const [linkExpirationMode, setLinkExpirationMode] = useState<ExpirationMode>("never");
  const [linkDuration, setLinkDuration] = useState("1d");
  const [createdUrl, setCreatedUrl] = useState("");
  const { t } = useAppLocale();

  useEffect(() => {
    setCustomSlug("");
    setLinkExpirationMode("never");
    setLinkDuration("1d");
    setCreatedUrl("");
  }, [file?.id]);

  const createLink = $api.useMutation("post", "/v1/files/{fileId}/shares");

  const createPublicLink = async () => {
    if (!file) return;
    const slug = customSlug.trim();
    try {
      const result = await createLink.mutateAsync({
        params: {
          path: { fileId: file.id },
          header: { "Idempotency-Key": newIdempotencyKey() },
        },
        ...(slug ? { headers: { "X-Share-Slug": slug } } : {}),
        body: {
          permission: "read",
          expiresAt: expirationDate(linkExpirationMode, linkDuration, t),
        },
      });
      const publicUrl = new URL(result.publicUrl, window.location.origin).toString();
      setCreatedUrl(publicUrl);
      await copyText(publicUrl);
      toast.success(t("share.linkCreated"));
    } catch (error) {
      toast.error(t("share.linkCreateFailed"), {
        description: userMessage(error),
      });
    }
  };

  return (
    <AppDialog
      open={Boolean(file)}
      onOpenChange={onOpenChange}
      title={file ? t("share.titleName", { name: file.name }) : t("share.titleItem")}
      description="Create a public viewer link."
      size="lg"
      className="sm:w-[min(92vw,38rem)]"
      bodyClassName="py-4"
      footer={
        <Button variant="secondary" onPress={() => onOpenChange(false)}>
          {t("share.close")}
        </Button>
      }
    >
      <div className="grid gap-4">
        <section className="grid gap-4 rounded-2xl border border-border bg-default/10 p-4">
          <ControlField label={t("share.expiration")}>
            <ExpirationPicker
              mode={linkExpirationMode}
              duration={linkDuration}
              onModeChange={setLinkExpirationMode}
              onDurationChange={setLinkDuration}
            />
          </ControlField>

          <TextField value={customSlug} onChange={setCustomSlug}>
            <Label>Custom link (opsional)</Label>
            <Input placeholder="Contoh: video-angel (huruf, angka, - atau _, min 3 karakter)" />
          </TextField>

          <div>
            <Button
              variant="primary"
              isDisabled={createLink.isPending}
              onPress={() => void createPublicLink()}
            >
              {t("share.createLink")}
            </Button>
          </div>

          {createdUrl ? (
            <div className="flex gap-2 rounded-xl border border-border bg-surface p-3">
              <Input readOnly value={createdUrl} className="min-w-0 flex-1" />
              <Button
                size="sm"
                variant="secondary"
                onPress={async () => {
                  try {
                    await copyText(createdUrl);
                    toast.success(t("share.linkCopied"));
                  } catch (error) {
                    toast.error(t("share.linkCopyFailed"), {
                      description: userMessage(error),
                    });
                  }
                }}
              >
                {t("share.copy")}
              </Button>
            </div>
          ) : null}
        </section>
      </div>
    </AppDialog>
  );
}

function ControlField({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="grid gap-1.5">
      <span className="text-xs font-medium text-muted">{label}</span>
      {children}
    </div>
  );
}

function ExpirationPicker({
  mode,
  duration,
  onModeChange,
  onDurationChange,
}: {
  mode: ExpirationMode;
  duration: string;
  onModeChange: (value: ExpirationMode) => void;
  onDurationChange: (value: string) => void;
}) {
  const { t } = useAppLocale();
  return (
    <div className="grid gap-2">
      <Select
        aria-label={t("share.expirationAria")}
        className="w-full"
        selectedKey={mode}
        onSelectionChange={(key) => onModeChange(String(key) as ExpirationMode)}
      >
        <Select.Trigger className="h-9 min-h-9 py-1.5">
          <Select.Value>{expirationLabel(mode, t)}</Select.Value>
          <Select.Indicator />
        </Select.Trigger>
        <Select.Popover>
          <ListBox>
            <ListBox.Item id="never" textValue={t("share.noExpiration")}>
              {t("share.noExpiration")}
            </ListBox.Item>
            <ListBox.Item id="1h" textValue={t("share.expHour")}>
              {t("share.expHour")}
            </ListBox.Item>
            <ListBox.Item id="1d" textValue={t("share.expDay")}>
              {t("share.expDay")}
            </ListBox.Item>
            <ListBox.Item id="7d" textValue={t("share.exp7")}>
              {t("share.exp7")}
            </ListBox.Item>
            <ListBox.Item id="30d" textValue={t("share.exp30")}>
              {t("share.exp30")}
            </ListBox.Item>
            <ListBox.Item id="custom" textValue={t("share.expCustom")}>
              {t("share.expCustomMore")}
            </ListBox.Item>
          </ListBox>
        </Select.Popover>
      </Select>
      {mode === "custom" ? (
        <TextField value={duration} onChange={onDurationChange}>
          <Input aria-label={t("share.customAria")} placeholder={t("share.customPlaceholder")} />
        </TextField>
      ) : null}
    </div>
  );
}

function expirationLabel(mode: ExpirationMode, t: (key: string) => string) {
  if (mode === "never") return t("share.noExpiration");
  if (mode === "1h") return t("share.expHour");
  if (mode === "1d") return t("share.expDay");
  if (mode === "7d") return t("share.exp7");
  if (mode === "30d") return t("share.exp30");
  return t("share.expCustom");
}

function expirationDate(
  mode: ExpirationMode,
  duration: string,
  t: (key: string) => string,
): string | undefined {
  if (mode === "never") return undefined;
  const milliseconds = parseDuration(mode === "custom" ? duration : mode, t);
  const expiresAt = new Date(Date.now() + milliseconds);
  if (!Number.isFinite(expiresAt.getTime())) throw new Error(t("share.tooLarge"));
  return expiresAt.toISOString();
}

function parseDuration(input: string, t: (key: string) => string): number {
  const value = input.trim();
  if (!value) throw new Error(t("share.enterDuration"));

  const pattern = /(\d+(?:\.\d+)?)(ms|s|m|h|d|w|M|y)/g;
  let total = 0;
  let offset = 0;
  for (const match of value.matchAll(pattern)) {
    if (match.index !== offset) throw new Error(t("share.invalidDuration"));
    total += Number(match[1]) * DURATION_UNITS[match[2]];
    offset = match.index + match[0].length;
  }
  if (offset !== value.length || !Number.isFinite(total) || total <= 0) {
    throw new Error(t("share.invalidHint"));
  }
  return total;
}
