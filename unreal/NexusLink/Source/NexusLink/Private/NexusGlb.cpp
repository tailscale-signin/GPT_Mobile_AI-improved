#include "NexusGlb.h"
#include "NexusGeometry.h"
#include "NexusPolicy.h"

#include "Containers/StringConv.h"
#include "Dom/JsonObject.h"
#include "Dom/JsonValue.h"
#include "Serialization/JsonReader.h"
#include "Serialization/JsonSerializer.h"

namespace NexusLink
{
namespace Glb
{
using FItems = TArray<TSharedPtr<FJsonValue>>;

static const FJsonObject* Object(const FItems& Items, int32 Index)
{
    const TSharedPtr<FJsonObject>* Item = nullptr;
    return Items.IsValidIndex(Index) && Items[Index] && Items[Index]->TryGetObject(Item) && Item && Item->IsValid()
        ? Item->Get() : nullptr;
}

// TryGetNumberField(int32&) can round non-integral JSON numbers. Offsets and indices must be exact.
static int32 Number(const FJsonObject& Item, const TCHAR* Key, int32 Missing = -1)
{
    if (!Item.HasField(Key)) return Missing;
    double Value = 0;
    return Item.HasTypedField<EJson::Number>(Key) && Item.TryGetNumberField(Key, Value) &&
        Policy::Integer(Value, 0, MAX_int32) ? static_cast<int32>(Value) : -1;
}

static bool Uses(const FJsonObject& Item, const TCHAR* Name)
{
    const TSharedPtr<FJsonObject>* Extensions = nullptr;
    return Item.HasField(TEXT("extensions")) && (!Item.TryGetObjectField(TEXT("extensions"), Extensions) ||
        !Extensions || !Extensions->IsValid() || (*Extensions)->HasField(Name));
}

struct FLayout
{
    TArray<Geometry::View> Views;
    TArray<Geometry::Accessor> Accessors;
    const FItems* Specs = nullptr;

    bool Read(const FJsonObject& Root, int32 Size)
    {
        const FItems* Items = nullptr;
        if (!Root.TryGetArrayField(TEXT("bufferViews"), Items) || Items->IsEmpty() || Items->Num() > 8192 ||
            !Root.TryGetArrayField(TEXT("accessors"), Specs) || Specs->IsEmpty() || Specs->Num() > 8192) return false;
        for (int32 I = 0; I < Items->Num(); ++I)
        {
            const auto* Item = Object(*Items, I);
            if (!Item || Number(*Item, TEXT("buffer")) != 0 || Uses(*Item, TEXT("EXT_meshopt_compression"))) return false;
            const Geometry::View View{Number(*Item, TEXT("byteOffset"), 0), Number(*Item, TEXT("byteLength")),
                                      Number(*Item, TEXT("byteStride"), 0)};
            if (!View.Fits(Size) || (Item->HasField(TEXT("byteStride")) && !View.Stride)) return false;
            Views.Add(View);
        }
        int64 Total = 0;
        for (int32 I = 0; I < Specs->Num(); ++I)
        {
            const auto* Spec = Object(*Specs, I);
            FString Shape;
            if (!Spec || Spec->HasField(TEXT("sparse")) || !Spec->TryGetStringField(TEXT("type"), Shape)) return false;
            const int32 Ref = Number(*Spec, TEXT("bufferView"));
            if (!Views.IsValidIndex(Ref)) return false;
            const int32 Type = Number(*Spec, TEXT("componentType"));
            const int32 Unit = Type == 5120 || Type == 5121 ? 1 : Type == 5122 || Type == 5123 ? 2 :
                Type == 5125 || Type == 5126 ? 4 : 0;
            const int32 Width = Shape == TEXT("SCALAR") ? 1 : Shape == TEXT("VEC2") ? 2 : Shape == TEXT("VEC3") ? 3 :
                Shape == TEXT("VEC4") ? 4 : 0;
            const Geometry::Accessor A{Views[Ref], Number(*Spec, TEXT("byteOffset"), 0), Number(*Spec, TEXT("count")), Unit * Width};
            bool Normalized = false;
            if (Spec->HasField(TEXT("normalized")) && (!Spec->HasTypedField<EJson::Boolean>(TEXT("normalized")) ||
                !Spec->TryGetBoolField(TEXT("normalized"), Normalized) || (Normalized && Type >= 5125))) return false;
            if (!A.Fits(Size) || !A.Aligned(Unit) || (Total += A.Count) > 24000000) return false;
            Accessors.Add(A);
        }
        return true;
    }

    bool CheckPrimitive(const FJsonObject& Part, const uint8* Bin, int32 Size, FReview& Review) const
    {
        const TSharedPtr<FJsonObject>* Attributes = nullptr;
        if (Number(Part, TEXT("mode"), 4) != 4 || Uses(Part, TEXT("KHR_draco_mesh_compression")) ||
            !Part.TryGetObjectField(TEXT("attributes"), Attributes) || !Attributes || !Attributes->IsValid()) return false;
        const int32 Ref = Number(**Attributes, TEXT("POSITION"));
        if (!Accessors.IsValidIndex(Ref) || Number(*Object(*Specs, Ref), TEXT("componentType")) != 5126) return false;
        const auto& Positions = Accessors[Ref];
        if (Positions.Width != 12 || Positions.Count > Geometry::MaxElements - Review.Vertices) return false;
        for (const auto& Field : (*Attributes)->Values)
        {
            const int32 Attribute = Number(**Attributes, *Field.Key);
            if (!Accessors.IsValidIndex(Attribute) || Accessors[Attribute].Count != Positions.Count) return false;
        }
        int32 Count = Positions.Count;
        if (Part.HasField(TEXT("indices")))
        {
            const int32 Index = Number(Part, TEXT("indices"));
            if (!Accessors.IsValidIndex(Index)) return false;
            const auto* Spec = Object(*Specs, Index);
            const auto& A = Accessors[Index];
            const int32 Component = Number(*Spec, TEXT("componentType"));
            if ((Spec->HasField(TEXT("normalized")) && Spec->GetBoolField(TEXT("normalized"))) ||
                Spec->GetStringField(TEXT("type")) != TEXT("SCALAR") ||
                (Component != 5121 && Component != 5123 && Component != 5125) ||
                A.Count > 3 * (Geometry::MaxElements - Review.Triangles) ||
                !Geometry::Indices(Bin, Size, A, Positions.Count)) return false;
            Count = A.Count;
        }
        if (Count % 3 || Count / 3 > Geometry::MaxElements - Review.Triangles) return false;
        // Reaching the preview sample limit never bypasses validation of the remaining points.
        if (!Geometry::Positions(Bin, Size, Positions, [&Review](float X, float Y, float Z)
        {
            if (Review.Preview.Num() < 2048) Review.Preview.Emplace(X, Y, Z);
        })) return false;
        Review.Vertices += Positions.Count;
        Review.Triangles += Count / 3;
        return true;
    }
};

static bool CountInstances(const FJsonObject& Root, const TArray<FIntPoint>& Counts, FReview& Review)
{
    const FItems* Nodes = nullptr;
    if (!Root.HasField(TEXT("nodes"))) return true;
    if (!Root.TryGetArrayField(TEXT("nodes"), Nodes) || Nodes->Num() > 4096) return false;
    TArray<int32> Parents;
    Parents.Init(INDEX_NONE, Nodes->Num());
    int32 Vertices = 0, Triangles = 0;
    for (int32 I = 0; I < Nodes->Num(); ++I)
    {
        const auto* Node = Object(*Nodes, I);
        if (!Node || Node->HasField(TEXT("skin")) || Uses(*Node, TEXT("EXT_mesh_gpu_instancing"))) return false;
        if (Node->HasField(TEXT("mesh")))
        {
            const int32 Index = Number(*Node, TEXT("mesh"));
            if (!Counts.IsValidIndex(Index)) return false;
            Vertices += Counts[Index].X;
            Triangles += Counts[Index].Y;
            if (Vertices > Geometry::MaxElements || Triangles > Geometry::MaxElements) return false;
        }
        if (!Node->HasField(TEXT("children"))) continue;
        const FItems* Children = nullptr;
        if (!Node->TryGetArrayField(TEXT("children"), Children)) return false;
        for (const auto& Child : *Children)
        {
            double Value = 0;
            if (!Child || Child->Type != EJson::Number || !Child->TryGetNumber(Value) ||
                !Policy::Integer(Value, 0, Nodes->Num() - 1)) return false;
            const int32 Index = static_cast<int32>(Value);
            if (Parents[Index] != INDEX_NONE) return false;
            Parents[Index] = I;
        }
    }
    for (int32 I = 0; I < Parents.Num(); ++I)
    {
        int32 Depth = 0;
        for (int32 P = Parents[I]; P != INDEX_NONE; P = Parents[P]) if (++Depth > 48) return false;
    }
    Review.Vertices = Vertices;
    Review.Triangles = Triangles;
    return Triangles > 0;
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

    if (!Geometry::WithinJsonBudget(Bytes.GetData() + 20, static_cast<int32>(JsonSize)))
        return TEXT("Simplify deeply nested or oversized GLB metadata.");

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
    const auto* Bin = Bytes.GetData() + 28 + JsonSize;
    const int32 SizeBytes = static_cast<int32>(Length);
    Glb::FLayout Layout;
    if (!Layout.Read(*Root, SizeBytes))
        return TEXT("Check the embedded data ranges. Use uncompressed, non-sparse vertex and index buffers.");
    const FArray* Materials = nullptr;
    if (Root->HasField(TEXT("materials")) && (!Root->TryGetArrayField(TEXT("materials"), Materials) || Materials->Num() > 256))
        return TEXT("Use at most 256 materials.");
    TArray<FIntPoint> Counts;
    const FArray* Meshes = nullptr;
    if (!Root->TryGetArrayField(TEXT("meshes"), Meshes) || Meshes->IsEmpty() || Meshes->Num() > 2048)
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
        const FIntPoint Prior(Review.Vertices, Review.Triangles);
        for (const auto& Part : *Primitives)
        {
            const TSharedPtr<FJsonObject>* Primitive = nullptr;
            if (!Part.IsValid() || !Part->TryGetObject(Primitive) || !Primitive->IsValid() ||
                (*Primitive)->HasField(TEXT("targets")))
            {
                return TEXT("Use static geometry without morph targets.");
            }
            if ((*Primitive)->HasField(TEXT("material")) &&
                (!Materials || !Materials->IsValidIndex(Glb::Number(**Primitive, TEXT("material")))))
                return TEXT("A primitive references a missing material.");
            if (!Layout.CheckPrimitive(**Primitive, Bin, SizeBytes, Review))
                return TEXT("Check triangle indices and finite positions. Use up to 500,000 vertices and 500,000 triangles.");
        }
        Counts.Emplace(Review.Vertices - Prior.X, Review.Triangles - Prior.Y);
    }
    if (!Glb::CountInstances(*Root, Counts, Review))
        return TEXT("Check mesh references, hierarchy depth, instance counts and duplicate child nodes.");
    Review.Meshes = Meshes->Num();

    if (Root->HasField(TEXT("images")))
    {
        const FArray* Images = nullptr;
        if (!Root->TryGetArrayField(TEXT("images"), Images) || Images->Num() > 16)
        {
            return TEXT("Invalid image list.");
        }
        int32 TotalPixels = 0;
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
            const int32 Index = Glb::Number(**Image, TEXT("bufferView"));
            if (!Layout.Views.IsValidIndex(Index)) return TEXT("A texture references a missing data range.");
            const auto& View = Layout.Views[Index];
            const int32 Pixels = Geometry::ImagePixels(Bin + View.Start, View.Length, Mime == TEXT("image/png"));
            if (!Pixels || View.Stride || (TotalPixels += Pixels) > Geometry::MaxPixels)
                return TEXT("Check image headers. Use embedded textures up to 4096 pixels per side and 64 megapixels total.");
        }
        Review.Images = Images->Num();
    }
    return {};
}
}
