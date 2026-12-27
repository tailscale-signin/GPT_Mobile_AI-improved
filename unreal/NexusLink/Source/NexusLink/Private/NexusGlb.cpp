#include "NexusGlb.h"

#include "Containers/StringConv.h"
#include "Dom/JsonObject.h"
#include "Dom/JsonValue.h"
#include "Serialization/JsonReader.h"
#include "Serialization/JsonSerializer.h"

namespace NexusLink
{
// Read a bounded sample in mesh-local coordinates for the approval UI. No scene,
// material or package is created. Ignore unsupported layouts instead of guessing.
static void SamplePrimitive(const FJsonObject& Root, const FJsonObject& Part, const uint8* Bin,
                            int32 Size, TArray<FVector3f>& Preview)
{
    if (Preview.Num() >= 2048) return;
    const TSharedPtr<FJsonObject>* Attributes = nullptr;
    const TSharedPtr<FJsonObject>* Accessor = nullptr;
    const TSharedPtr<FJsonObject>* View = nullptr;
    const TArray<TSharedPtr<FJsonValue>>* Accessors = nullptr;
    const TArray<TSharedPtr<FJsonValue>>* Views = nullptr;
    int32 Index = 0, Type = 0, Count = 0, Offset = 0, Start = 0, Stride = 12, Length = 0, Buffer = 0;
    FString Shape;
    if (!Part.TryGetObjectField(TEXT("attributes"), Attributes) || !Attributes->IsValid() ||
        !(*Attributes)->TryGetNumberField(TEXT("POSITION"), Index) ||
        !Root.TryGetArrayField(TEXT("accessors"), Accessors) || !Accessors->IsValidIndex(Index) ||
        !(*Accessors)[Index] || !(*Accessors)[Index]->TryGetObject(Accessor) || !Accessor->IsValid() ||
        !(*Accessor)->TryGetNumberField(TEXT("componentType"), Type) || Type != 5126 ||
        !(*Accessor)->TryGetStringField(TEXT("type"), Shape) || Shape != TEXT("VEC3") ||
        (*Accessor)->HasField(TEXT("sparse")) || !(*Accessor)->TryGetNumberField(TEXT("count"), Count) ||
        !(*Accessor)->TryGetNumberField(TEXT("bufferView"), Index) || !Root.TryGetArrayField(TEXT("bufferViews"), Views) ||
        !Views->IsValidIndex(Index) || !(*Views)[Index] || !(*Views)[Index]->TryGetObject(View) || !View->IsValid() ||
        !(*View)->TryGetNumberField(TEXT("buffer"), Buffer) || Buffer != 0 ||
        !(*View)->TryGetNumberField(TEXT("byteLength"), Length)) return;

    (*View)->TryGetNumberField(TEXT("byteStride"), Stride);
    (*View)->TryGetNumberField(TEXT("byteOffset"), Start);
    (*Accessor)->TryGetNumberField(TEXT("byteOffset"), Offset);
    if (Start < 0 || Offset < 0 || Count < 1 || Count > 500000 || Stride < 12 || Stride > 252 ||
        int64(Start) + Length > Size || int64(Offset) + int64(Count - 1) * Stride + 12 > Length) return;

    const int32 Step = (Count + 511) / 512;
    for (int32 I = 0; I < Count && Preview.Num() < 2048; I += Step)
    {
        float P[3];
        FMemory::Memcpy(P, Bin + Start + Offset + I * Stride, sizeof(P));
        if (FMath::Abs(P[0]) < 1.e9f && FMath::Abs(P[1]) < 1.e9f && FMath::Abs(P[2]) < 1.e9f)
            Preview.Emplace(P[0], P[1], P[2]);
    }
}

FString CheckGlb(const TArray<uint8>& Bytes, FReview& Review)
{
    Review = {};
    if (Bytes.Num() < 32 || Bytes.Num() > MaxBytes)
    {
        return TEXT("Select a GLB up to 64 MiB with embedded geometry.");
    }

    // GLB integers are little-endian. Check chunk boundaries before reading the next header.
    const auto Word = [&Bytes](uint32 Offset)
    {
        const uint8* P = Bytes.GetData() + Offset;
        return uint32(P[0]) | (uint32(P[1]) << 8) | (uint32(P[2]) << 16) | (uint32(P[3]) << 24);
    };
    const uint32 Size = static_cast<uint32>(Bytes.Num());
    if (Word(0) != 0x46546C67u || Word(4) != 2 || Word(8) != Size)
    {
        return TEXT("Invalid GLB 2 header or file length.");
    }
    const uint32 JsonSize = Word(12);
    if (Word(16) != 0x4E4F534Au || !JsonSize || JsonSize % 4 || JsonSize > 4 * 1024 * 1024 || JsonSize > Size - 28)
    {
        return TEXT("Expected a valid JSON chunk of at most 4 MiB.");
    }
    const uint32 BinSize = Word(20 + JsonSize);
    if (Word(24 + JsonSize) != 0x004E4942u || !BinSize || BinSize % 4 || BinSize != Size - 28 - JsonSize)
    {
        return TEXT("Expected exactly one embedded binary chunk after the JSON.");
    }

    const FUTF8ToTCHAR Decoded(reinterpret_cast<const ANSICHAR*>(Bytes.GetData() + 20), static_cast<int32>(JsonSize));
    const FString Json(Decoded.Length(), Decoded.Get());
    TSharedPtr<FJsonObject> Root;
    const TSharedPtr<FJsonObject>* Asset = nullptr;
    FString Version;
    if (!FJsonSerializer::Deserialize(TJsonReaderFactory<>::Create(Json), Root) || !Root.IsValid() ||
        !Root->TryGetObjectField(TEXT("asset"), Asset) || !Asset->IsValid() ||
        !(*Asset)->TryGetStringField(TEXT("version"), Version) || Version != TEXT("2.0"))
    {
        return TEXT("The GLB must contain glTF 2.0 asset metadata.");
    }
    using FArray = TArray<TSharedPtr<FJsonValue>>;
    for (const TCHAR* Key : { TEXT("extensionsRequired"), TEXT("skins"), TEXT("animations") })
    {
        const FArray* Items = nullptr;
        if (Root->HasField(Key) && (!Root->TryGetArrayField(Key, Items) || Items->Num()))
        {
            return TEXT("Use a static export without required extensions, skinning or animation.");
        }
    }

    const FArray* Buffers = nullptr;
    const TSharedPtr<FJsonObject>* Buffer = nullptr;
    double Length = 0;
    if (!Root->TryGetArrayField(TEXT("buffers"), Buffers) || Buffers->Num() != 1 ||
        !(*Buffers)[0].IsValid() || !(*Buffers)[0]->TryGetObject(Buffer) || !Buffer->IsValid() ||
        (*Buffer)->HasField(TEXT("uri")) || !(*Buffer)->TryGetNumberField(TEXT("byteLength"), Length) ||
        !(Length > 0 && Length <= BinSize && BinSize - Length < 4 && Length == static_cast<uint32>(Length)))
    {
        return TEXT("Use a single embedded buffer with a matching byte count.");
    }
    const FArray* Meshes = nullptr;
    if (!Root->TryGetArrayField(TEXT("meshes"), Meshes) || Meshes->IsEmpty())
    {
        return TEXT("The asset does not list any meshes.");
    }
    for (const auto& Entry : *Meshes)
    {
        const TSharedPtr<FJsonObject>* Mesh = nullptr;
        const FArray* Primitives = nullptr;
        if (!Entry.IsValid() || !Entry->TryGetObject(Mesh) || !Mesh->IsValid() ||
            !(*Mesh)->TryGetArrayField(TEXT("primitives"), Primitives) || Primitives->IsEmpty())
        {
            return TEXT("Expected mesh primitives in every source mesh.");
        }
        for (const auto& Part : *Primitives)
        {
            const TSharedPtr<FJsonObject>* Primitive = nullptr;
            if (!Part.IsValid() || !Part->TryGetObject(Primitive) || !Primitive->IsValid() ||
                (*Primitive)->HasField(TEXT("targets")))
            {
                return TEXT("Use static geometry without morph targets.");
            }
            SamplePrimitive(*Root, **Primitive, Bytes.GetData() + 28 + JsonSize, static_cast<int32>(Length), Review.Preview);
        }
    }
    Review.Meshes = Meshes->Num();

    if (Root->HasField(TEXT("images")))
    {
        const FArray* Images = nullptr;
        if (!Root->TryGetArrayField(TEXT("images"), Images))
        {
            return TEXT("Invalid image list.");
        }
        for (const auto& Value : *Images)
        {
            const TSharedPtr<FJsonObject>* Image = nullptr;
            FString Mime;
            if (!Value.IsValid() || !Value->TryGetObject(Image) || !Image->IsValid() ||
                (*Image)->HasField(TEXT("uri")) || !(*Image)->HasField(TEXT("bufferView")) ||
                !(*Image)->TryGetStringField(TEXT("mimeType"), Mime) ||
                (Mime != TEXT("image/png") && Mime != TEXT("image/jpeg")))
            {
                return TEXT("Embed all images as PNG or JPEG buffer views. URI references are unsupported.");
            }
        }
        Review.Images = Images->Num();
    }
    return {};
}
}
